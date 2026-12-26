package com.nexuspeople.operations;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Regras de tarefas: quem pode ver e agir, aprovações, recorrência, histórico e avisos. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class TaskService {
    public enum Status {
        TODO("Não iniciada"), DOING("Em andamento"), WAITING("Aguardando terceiros"), REVIEW("Em revisão"), DONE("Concluída"), CANCELLED("Cancelada");

        final String label;
        Status(String label) { this.label = label; }
        boolean closed() { return this == DONE || this == CANCELLED; }
    }
    public enum Priority { LOW, NORMAL, HIGH, URGENT }
    public enum Recurrence { NONE, WEEKLY, MONTHLY, YEARLY }

    public record Item(@NotBlank @Size(max = 300) String text, boolean done) {}
    public record Draft(@NotBlank(message = "Dê um título.") @Size(max = 200) String title, @Size(max = 5000) String description, Priority priority, LocalDate dueOn,
                        Recurrence recurrence, UUID assigneeId, @Size(max = 30) List<UUID> participants, @Size(max = 50) List<@Valid Item> items, UUID employeeId,
                        boolean approval) {}
    private record Task(UUID id, String title, Status status, LocalDate dueOn, Recurrence recurrence, int recurrenceDay, boolean approval, String decision,
                        UUID assigneeId, UUID[] participants, UUID employeeId, UUID processId, UUID createdBy) {
        List<UUID> involved() {
            var all = new ArrayList<>(List.of(participants));
            all.add(assigneeId);
            all.add(createdBy);
            return all;
        }
        List<UUID> workers() {
            var all = new ArrayList<>(List.of(participants));
            all.add(assigneeId);
            return all;
        }
    }

    static final ZoneId BRAZIL = ZoneId.of("America/Sao_Paulo");
    /** Tarefas (alias t) que a pessoa pode ver: as de que participa ou, com a permissão de gerenciar, todas. */
    static String visible() {
        return Actor.require().can(Permission.TASKS_MANAGE) ? "true"
                : "(" + RESPONSIBLE + " or t.created_by = ctx_user() and t.process_id is null or ctx_user() = any(t.participants))";
    }
    /** Aprovação à espera de quem esta pessoa substitui hoje. */
    static final String COVERED = "coalesce(t.approval and t.decision is null and t.status <> 'CANCELLED' and t.assignee_id = any((select covered_by(ctx_user()))::uuid[]), false)";
    /** É com esta pessoa: responsável, substituto no período ou quem decidiu no lugar da responsável. */
    static final String RESPONSIBLE = "(t.assignee_id is not distinct from ctx_user() or t.decided_by is not distinct from ctx_user() or " + COVERED + ")";
    /** A etapa espera uma aprovação anterior do mesmo processo. */
    static final String BLOCKED = "exists (select 1 from task a where a.process_id = t.process_id and a.step < t.step and a.approval and a.decision is distinct from 'APPROVED')";

    /** Quem pediu é quem está decidindo, e a empresa não permite. O que uma automação iniciou é pedido de quem a configurou: senão, bastaria criar uma para se aprovar. */
    static final String SELF_APPROVAL = "((select block_self_approval from company_setting) and case when t.process_id is null then t.created_by = ctx_user()"
            + " else exists (select 1 from process sp where sp.id = t.process_id and sp.started_by = ctx_user()) end)";

    private final JdbcClient db;
    private final Notifications notifications;
    private final Audit audit;
    private final ObjectMapper json;

    TaskService(JdbcClient db, Notifications notifications, Audit audit, ObjectMapper json) {
        this.db = db;
        this.notifications = notifications;
        this.audit = audit;
        this.json = json;
    }

    public UUID create(Draft d, UUID processId, Integer step) {
        assertPeople(d.assigneeId(), d.participants());
        assertEmployee(d.employeeId());
        if (d.approval()) assertApprover(d.assigneeId());
        var recurrence = d.recurrence() == null ? Recurrence.NONE : d.recurrence();
        assertRecurrence(recurrence, d.dueOn(), d.approval());
        UUID id = db.sql("""
                insert into task (tenant_id, title, description, priority, due_on, recurrence, recurrence_day, approval, assignee_id, participants, items,
                                  employee_id, process_id, step, created_by, automatic)
                values (ctx_tenant(), :title, :description, :priority, cast(:due as date), :recurrence, extract(day from cast(:due as date)), :approval,
                        cast(:assignee as uuid), :participants, cast(:items as jsonb), cast(:employee as uuid), cast(:process as uuid), cast(:step as int), ctx_user(), :automatic)
                returning id""")
                .params(params(d, recurrence)).param("approval", d.approval()).param("automatic", Actor.isRoutine()).param("process", text(processId)).param("step", step).query(UUID.class).single();
        event(id, "CREATED", "");
        audit.record("TASK_CREATED", "TASK", id, Map.of("title", clean(d.title())));
        if (processId == null) {
            notifications.send(Collections.singletonList(d.assigneeId()), false, "Nova tarefa para você: " + clean(d.title()), "/tarefas/" + id, d.employeeId());
            tellSubstitute(id);
        }
        return id;
    }

    public void update(UUID id, Draft d) {
        var before = editable(id);
        assertOpen(before);
        assertPeople(d.assigneeId(), d.participants());
        if (d.employeeId() != null && !d.employeeId().equals(before.employeeId())) assertEmployee(d.employeeId());
        if (before.approval() && !Objects.equals(before.assigneeId(), d.assigneeId())) assertApprover(d.assigneeId());
        var recurrence = d.recurrence() == null || before.processId() != null ? Recurrence.NONE : d.recurrence();
        assertRecurrence(recurrence, d.dueOn(), before.approval());
        db.sql("""
                update task set title = :title, description = :description, priority = :priority, due_on = cast(:due as date), recurrence = :recurrence,
                    recurrence_day = extract(day from cast(:due as date)), assignee_id = cast(:assignee as uuid), participants = :participants,
                    items = cast(:items as jsonb), employee_id = cast(:employee as uuid), updated_at = now(),
                    due_anchor = case when due_on is not distinct from cast(:due as date) then due_anchor end where id = :id""")
                .params(params(d, recurrence)).param("id", id).update();
        if (!Objects.equals(before.assigneeId(), d.assigneeId())) {
            event(id, "ASSIGNED", d.assigneeId() == null ? "ninguém" : name(d.assigneeId()));
            notifications.send(Collections.singletonList(d.assigneeId()), false, "Agora é com você: " + clean(d.title()), "/tarefas/" + id, d.employeeId());
            tellSubstitute(id);
        }
        if (!Objects.equals(before.dueOn(), d.dueOn())) event(id, "DUE", d.dueOn() == null ? "" : d.dueOn().toString());
        event(id, "EDITED", "");
        audit.record("TASK_UPDATED", "TASK", id, Map.of("title", clean(d.title())));
    }

    public void items(UUID id, List<Item> items) {
        assertOpen(workable(id));
        db.sql("update task set items = cast(:items as jsonb), updated_at = now() where id = :id").param("items", json.writeValueAsString(items)).param("id", id).update();
    }

    /** Marca uma subtarefa sem tocar nas outras, para que duas pessoas possam trabalhar na mesma lista. */
    public void check(UUID id, int index, Item item) {
        assertOpen(workable(id));
        if (db.sql("update task set items = jsonb_set(items, array[cast(:index as text), 'done'], to_jsonb(cast(:done as boolean))), updated_at = now()"
                        + " where id = :id and items -> cast(:index as int) ->> 'text' = :text")
                .param("id", id).param("index", index).param("done", item.done()).param("text", item.text()).update() == 0)
            throw ApiException.conflict("A lista mudou enquanto você olhava. Atualize a página.");
    }

    public void comment(UUID id, String body) {
        var task = load(id, visible());
        event(id, "COMMENT", body.trim());
        // Quem só pediu o processo não abre a etapa; com essa pessoa, a conversa é no processo.
        boolean opens = task.processId() == null || db.sql("select exists (select 1 from membership m join role r on r.id = m.role_id where m.user_id = :user and 'TASKS_MANAGE' = any(r.permissions))")
                .param("user", task.createdBy()).query(Boolean.class).single();
        notifications.send(opens ? task.involved() : task.workers(), false, Actor.require().name() + " comentou em " + task.title(), "/tarefas/" + id, task.employeeId());
    }

    /** @param stop ao cancelar uma tarefa que se repete, encerra também as próximas */
    public void status(UUID id, Status status, boolean stop) {
        lockProcess(id);
        var task = workable(id);
        if (task.status() == status) return;
        if (task.approval() && status == Status.DONE) throw ApiException.invalid("Esta tarefa é uma aprovação: aprove ou recuse.");
        if (task.approval() && task.processId() != null && status == Status.CANCELLED)
            throw ApiException.invalid("Uma aprovação não pode ser pulada. Recuse, passe para outra pessoa ou cancele o processo.");
        if (task.decision() != null) throw ApiException.conflict("Uma aprovação decidida não pode ser reaberta.");
        if (status != Status.CANCELLED && status != Status.TODO) assertNotBlocked(id);
        change(task, status, stop);
    }

    /** Só quem é responsável, ou seu substituto no período, decide, mesmo que outra pessoa gerencie as tarefas. Para trocar quem decide, reatribua. */
    public void decide(UUID id, boolean approved, String comment) {
        lockProcess(id);
        var task = load(id, visible());
        if (!task.approval() || task.status().closed()) throw ApiException.conflict("Não há decisão pendente aqui.");
        boolean own = Actor.require().userId().equals(task.assigneeId());
        if (!own && !db.sql("select " + COVERED + " from task t where t.id = :id").param("id", id).query(Boolean.class).single()) throw ApiException.forbidden("Só a pessoa responsável pode decidir.");
        if (!Actor.require().can(Permission.APPROVALS_DECIDE)) throw ApiException.forbidden("O seu perfil não decide aprovações. Peça a quem gerencia as tarefas para passar esta a outra pessoa.");
        if (!approved && (comment == null || comment.isBlank())) throw ApiException.invalid("Explique por que está recusando.");
        if (approved && db.sql("select " + SELF_APPROVAL + " from task t where t.id = :id").param("id", id).query(Boolean.class).single())
            throw ApiException.conflict("O pedido é seu ou veio de uma automação sua, então outra pessoa precisa aprovar. Passe esta aprovação para alguém.");
        assertNotBlocked(id);
        db.sql("update task set decision = :decision, decided_by = ctx_user() where id = :id").param("decision", approved ? "APPROVED" : "REJECTED").param("id", id).update();
        event(id, approved ? "APPROVED" : "REJECTED", (own ? "" : "No lugar de " + name(task.assigneeId()) + ". ") + (comment == null ? "" : comment.trim()));
        audit.record(approved ? "APPROVAL_GRANTED" : "APPROVAL_REJECTED", "TASK", id,
                own ? Map.of("title", task.title()) : Map.of("title", task.title(), "insteadOf", name(task.assigneeId())));
        // Uma recusa já é avisada a todos no encerramento do processo.
        if (task.processId() == null) notifications.send(task.involved(), false, (approved ? "Aprovado: " : "Recusado: ") + task.title(), "/tarefas/" + id, task.employeeId());
        else if (approved) notifications.send(task.involved(), false, "Aprovado: " + task.title(), "/processos/" + task.processId(), task.employeeId());
        if (!approved && task.processId() != null) {
            db.sql("update process set status = 'REJECTED', finished_at = now() where id = :id").param("id", task.processId()).update();
            closeRemaining(task.processId(), id, "Processo recusado: ");
        }
        change(task, Status.DONE, false);
        if (approved && task.processId() != null) announceReleased(task.processId(), "released:" + id);
    }

    /** Encerra as etapas abertas de um processo que parou no meio e avisa quem cuidava delas. */
    void closeRemaining(UUID processId, UUID except, String notice) {
        var people = new ArrayList<UUID>();
        db.sql("""
                update task set status = 'CANCELLED', finished_at = now(), updated_at = now()
                where process_id = :process and status not in ('DONE', 'CANCELLED') and id is distinct from cast(:except as uuid) returning id, assignee_id""")
                .param("process", processId).param("except", text(except)).query((rs, i) -> Arrays.asList(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))).list()
                .forEach(row -> { event(row.getFirst(), "STATUS", Status.CANCELLED.label); people.add(row.getLast()); });
        var process = process(processId);
        people.add(process.startedBy());
        notifications.send(people, false, notice + process.name(), "/processos/" + processId, process.employeeId());
    }

    private record Process(String name, String status, UUID startedBy, UUID employeeId) {}

    private Process process(UUID id) {
        return db.sql("select name, status, started_by, employee_id from process where id = :id").param("id", id).query(Process.class).single();
    }

    private void change(Task task, Status status, boolean stop) {
        db.sql("update task set status = :status, finished_at = case when :closed then now() end, updated_at = now() where id = :id")
                .param("status", status.name()).param("closed", status.closed()).param("id", task.id()).update();
        event(task.id(), "STATUS", status.label);
        audit.record("TASK_STATUS", "TASK", task.id(), Map.of("title", task.title(), "status", status.label));
        if (status.closed() && !stop && task.recurrence() != Recurrence.NONE) repeat(task);
        if (task.processId() != null) followProcess(task, status);
        else if (status.closed()) notifications.send(List.of(task.createdBy()), false, status.label + ": " + task.title(), "/tarefas/" + task.id(), task.employeeId());
    }

    private void followProcess(Task task, Status status) {
        var process = process(task.processId());
        if (process.status().equals("REJECTED") || process.status().equals("CANCELLED")) {
            if (!status.closed()) throw ApiException.conflict("O processo já foi encerrado.");
            return;
        }
        long[] left = db.sql("select count(*) filter (where status not in ('DONE', 'CANCELLED')), count(*) filter (where status = 'DONE') from task where process_id = :id")
                .param("id", task.processId()).query((rs, i) -> new long[]{rs.getLong(1), rs.getLong(2)}).single();
        boolean finished = left[0] == 0;
        String result = !finished ? "OPEN" : left[1] == 0 ? "CANCELLED" : "DONE"; // sem nenhuma etapa feita, nada foi concluído
        if (result.equals("DONE")) {
            var missing = db.sql("select name from missing_documents(:id)").param("id", task.processId()).query(String.class).list();
            if (!missing.isEmpty()) throw ApiException.conflict("Para concluir o processo, falta anexar: " + String.join(", ", missing) + ".");
        }
        db.sql("update process set status = :status, finished_at = case when :done then now() end where id = :id")
                .param("status", result).param("done", finished).param("id", task.processId()).update();
        if (finished) {
            boolean done = result.equals("DONE");
            audit.record(done ? "PROCESS_DONE" : "PROCESS_CANCELLED", "PROCESS", task.processId(), Map.of("name", process.name()));
            notifications.send(List.of(process.startedBy()), false, (done ? "Processo concluído: " : "Processo cancelado: ") + process.name(), "/processos/" + task.processId(), process.employeeId());
        } else if (status.closed()) announceNext(task.processId());
    }

    /** Quem substitui a pessoa responsável também fica sabendo da aprovação que já pode ser decidida, uma vez. */
    void tellSubstitute(UUID taskId) {
        db.sql("select s.substitute_id, t.title, t.employee_id, t.assignee_id from task t join approval_substitute s on s.user_id = t.assignee_id and brazil_today() between s.starts_on and s.ends_on"
                + " where t.id = :id and t.approval and t.decision is null and s.substitute_id is distinct from ctx_user() and not " + BLOCKED).param("id", taskId).query(rs -> {
            notifications.sendOnce(rs.getObject("substitute_id", UUID.class), "cover:" + taskId + ":" + rs.getString("assignee_id"),
                    "No lugar de " + name(rs.getObject("assignee_id", UUID.class)) + ": " + rs.getString("title"), "/tarefas/" + taskId, rs.getObject("employee_id", UUID.class));
        });
    }

    private void tellSubstitutes(UUID processId) {
        db.sql("select t.id from task t where t.process_id = :id and t.approval and t.status not in ('DONE', 'CANCELLED')").param("id", processId).query(UUID.class).list().forEach(this::tellSubstitute);
    }

    /** Avisa quem cuida da próxima etapa liberada, uma vez por etapa. */
    void announceNext(UUID processId) {
        var process = process(processId);
        db.sql("select t.id, t.title, t.assignee_id from task t where t.process_id = :id and t.status = 'TODO' and not " + BLOCKED + " order by t.step limit 1")
                .param("id", processId).query(rs -> {
                    UUID user = rs.getObject("assignee_id", UUID.class);
                    if (user != null && !user.equals(Actor.require().userId())) notifications.sendOnce(user, "step:" + rs.getString("id"),
                            "Próxima etapa de " + process.name() + ": " + rs.getString("title"), "/tarefas/" + rs.getString("id"), process.employeeId());
                });
        tellSubstitutes(processId);
    }

    /** Um aviso por pessoa com as etapas que ela já pode fazer. */
    void announceReleased(UUID processId, String key) {
        var process = process(processId);
        db.sql("select t.assignee_id, count(*) as steps, (array_agg(t.title order by t.step))[1] as first from task t where t.process_id = :id and t.status = 'TODO' and not "
                + BLOCKED + " and t.assignee_id is distinct from ctx_user() and t.assignee_id is not null group by t.assignee_id").param("id", processId).query(rs -> {
            long steps = rs.getLong("steps");
            notifications.sendOnce(rs.getObject("assignee_id", UUID.class), key, process.name() + ": " + (steps == 1 ? "a etapa " + rs.getString("first") + " é sua"
                    : steps + " etapas são suas, a começar por " + rs.getString("first")), "/processos/" + processId, process.employeeId());
        });
        tellSubstitutes(processId);
    }

    /** A próxima ocorrência nasce quando esta termina e nunca nasce atrasada. */
    private void repeat(Task task) {
        var today = LocalDate.now(BRAZIL);
        var due = task.dueOn();
        do {
            due = switch (task.recurrence()) {
                case WEEKLY -> due.plusWeeks(1);
                case YEARLY -> due.plusYears(1);
                default -> {
                    var month = YearMonth.from(due).plusMonths(1);
                    yield month.atDay(Math.min(task.recurrenceDay(), month.lengthOfMonth()));
                }
            };
        } while (due.isBefore(today));
        UUID next = db.sql("""
                insert into task (tenant_id, title, description, priority, due_on, recurrence, recurrence_day, assignee_id, participants, items, employee_id, created_by)
                select tenant_id, title, description, priority, cast(:due as date), recurrence, recurrence_day, assignee_id, participants,
                       (select coalesce(jsonb_agg(i || '{"done": false}'), '[]') from jsonb_array_elements(items) i), employee_id, created_by
                from task where id = :id returning id""").param("due", due).param("id", task.id()).query(UUID.class).single();
        event(next, "CREATED", "Repetição automática");
        db.sql("update task set recurrence = 'NONE' where id = :id").param("id", task.id()).update(); // reabrir e concluir de novo não gera outra
    }

    /** Mudanças nas etapas de um mesmo processo acontecem uma de cada vez. */
    private void lockProcess(UUID taskId) {
        db.sql("select p.id from process p join task t on t.process_id = p.id where t.id = :id for update of p").param("id", taskId).query(UUID.class).optional();
    }

    private void assertNotBlocked(UUID id) {
        if (db.sql("select " + BLOCKED + " from task t where t.id = :id").param("id", id).query(Boolean.class).single())
            throw ApiException.conflict("Esta etapa espera uma aprovação anterior.");
    }

    private static void assertOpen(Task task) {
        if (task.status().closed()) throw ApiException.conflict("A tarefa já foi encerrada. Reabra-a para alterar.");
    }

    private static void assertRecurrence(Recurrence recurrence, LocalDate due, boolean approval) {
        if (recurrence == Recurrence.NONE) return;
        if (due == null) throw ApiException.invalid("Uma tarefa que se repete precisa de prazo.");
        if (approval) throw ApiException.invalid("Uma aprovação não pode se repetir.");
    }

    private Task editable(UUID id) {
        return load(id, Actor.require().can(Permission.TASKS_MANAGE) ? "true" : "t.created_by = ctx_user() and t.process_id is null");
    }

    private Task workable(UUID id) {
        return load(id, Actor.require().can(Permission.TASKS_MANAGE) ? "true" : "(t.created_by = ctx_user() and t.process_id is null or t.assignee_id = ctx_user())");
    }

    /** Quem vê mas não pode agir recebe uma explicação; quem não vê, "não encontrado". */
    private Task load(UUID id, String rule) {
        var task = db.sql("select t.* from task t where t.id = :id and " + rule + " for update").param("id", id).query((rs, i) -> new Task(
                rs.getObject("id", UUID.class), rs.getString("title"), Status.valueOf(rs.getString("status")), rs.getObject("due_on", LocalDate.class),
                Recurrence.valueOf(rs.getString("recurrence")), rs.getInt("recurrence_day"), rs.getBoolean("approval"), rs.getString("decision"),
                rs.getObject("assignee_id", UUID.class), (UUID[]) rs.getArray("participants").getArray(), rs.getObject("employee_id", UUID.class),
                rs.getObject("process_id", UUID.class), rs.getObject("created_by", UUID.class))).optional();
        if (task.isEmpty() && db.sql("select exists (select 1 from task t where t.id = :id and " + visible() + ")").param("id", id).query(Boolean.class).single())
            throw ApiException.forbidden("Só quem criou ou é responsável pode fazer isso.");
        return task.orElseThrow(ApiException::notFound);
    }

    void assertPeople(UUID assignee, List<UUID> participants) {
        var users = new ArrayList<UUID>();
        if (assignee != null) users.add(assignee);
        if (participants != null) users.addAll(participants);
        long wanted = users.stream().distinct().count();
        if (wanted > 0 && db.sql("""
                select count(*) from membership m join role r on r.id = m.role_id
                where m.user_id = any(:users) and m.status <> 'DISABLED' and 'TASKS_USE' = any(r.permissions)""")
                .param("users", users.toArray(UUID[]::new)).query(Long.class).single() != wanted) throw ApiException.invalid("Escolha pessoas com acesso às tarefas.");
    }

    void assertApprover(UUID user) {
        if (user == null) throw ApiException.invalid("Uma aprovação precisa de responsável.");
        if (!db.sql("select exists (select 1 from membership m join role r on r.id = m.role_id where m.user_id = :user and m.status <> 'DISABLED' and 'APPROVALS_DECIDE' = any(r.permissions))")
                .param("user", user).query(Boolean.class).single()) throw ApiException.invalid("Esta pessoa não pode decidir aprovações. Escolha outra ou ajuste o perfil dela.");
    }

    void assertEmployee(UUID id) {
        if (id == null) return;
        if (!Actor.require().can(Permission.PEOPLE_VIEW) || db.sql("select 1 from employee e where e.id = :id" + PeopleFilter.scope())
                .params(PeopleFilter.scopeParams()).param("id", id).query(Integer.class).optional().isEmpty()) throw ApiException.invalid("Colaborador não encontrado.");
    }

    private String name(UUID userId) {
        return db.sql("select display_name from membership where user_id = :id").param("id", userId).query(String.class).single();
    }

    private Map<String, Object> params(Draft d, Recurrence recurrence) {
        var p = new HashMap<String, Object>();
        p.put("title", clean(d.title()));
        p.put("description", d.description() == null ? "" : d.description().trim());
        p.put("priority", (d.priority() == null ? Priority.NORMAL : d.priority()).name());
        p.put("due", d.dueOn() == null ? null : d.dueOn().toString());
        p.put("recurrence", recurrence.name());
        p.put("assignee", text(d.assigneeId()));
        p.put("participants", d.participants() == null ? new UUID[0] : d.participants().stream().distinct().toArray(UUID[]::new));
        p.put("items", json.writeValueAsString(d.items() == null ? List.of() : d.items()));
        p.put("employee", text(d.employeeId()));
        return p;
    }

    private void event(UUID task, String kind, String body) {
        db.sql("insert into task_event (tenant_id, task_id, actor_id, kind, body) values (ctx_tenant(), :task, ctx_user(), :kind, :body)")
                .param("task", task).param("kind", kind).param("body", body).update();
    }

    /** Títulos vão para avisos e e-mails: uma linha só, sem caracteres invisíveis. */
    static String clean(String text) {
        String line = text.replaceAll("[\\p{Cntrl}\\p{Cf}\\s]+", " ").strip();
        if (line.isEmpty()) throw ApiException.invalid("Dê um título.");
        return line;
    }

    private static String text(UUID id) { return id == null ? null : id.toString(); }
}
