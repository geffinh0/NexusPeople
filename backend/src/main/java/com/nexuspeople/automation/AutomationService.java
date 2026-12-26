package com.nexuspeople.automation;

import com.nexuspeople.access.ActAs;
import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.operations.Notifications;
import com.nexuspeople.operations.ProcessController;
import com.nexuspeople.operations.TaskService;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.TenantScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Executa as automações em dois passos: primeiro cada fato vira, uma única vez, uma execução pendente; depois cada
 * execução roda na sua própria transação, com o acesso de quem configurou.
 */
@Service
public class AutomationService {
    /** Uma carga inicial não pode virar milhares de tarefas. */
    static final int MAX_PER_BATCH = 50;
    private static final Logger LOG = LoggerFactory.getLogger(AutomationService.class);
    private static final ZoneId BRAZIL = ZoneId.of("America/Sao_Paulo");

    record Automation(UUID id, String name, Rule.Trigger trigger, Rule.Config config, List<Rule.Action> actions, UUID runAs, java.time.OffsetDateTime activeSince) {}
    private record Event(long id, String kind, UUID subjectId, String detail, UUID automationId, String batch, java.time.OffsetDateTime createdAt) {}
    private record Pending(UUID id, UUID automationId, UUID subjectId, UUID runAs) {}
    private record Subject(UUID employeeId, String link) {}

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final TenantScope scope;
    private final ActAs actAs;
    private final TaskService tasks;
    private final ProcessController processes;
    private final Notifications notifications;
    private final ObjectMapper json;

    AutomationService(JdbcClient db, TransactionTemplate tx, TenantScope scope, ActAs actAs, TaskService tasks, ProcessController processes,
                      Notifications notifications, ObjectMapper json) {
        this.db = db;
        this.tx = tx;
        this.scope = scope;
        this.actAs = actAs;
        this.tasks = tasks;
        this.processes = processes;
        this.notifications = notifications;
        this.json = json;
    }

    @Scheduled(fixedDelayString = "PT30S", initialDelayString = "PT30S")
    public void run() {
        for (UUID tenant : db.sql("select companies_with_automation_work()").query(UUID.class).list()) {
            try {
                tx.executeWithoutResult(t -> { scope.enter(null, tenant, false); match(); });
                List<Pending> pending = tx.execute(t -> {
                    scope.enter(null, tenant, false);
                    return db.sql("""
                            select r.id, r.automation_id, r.subject_id, a.run_as from automation_run r join automation a on a.id = r.automation_id
                            where r.status = 'PENDING' order by r.created_at limit 200""").query(Pending.class).list();
                });
                for (var p : pending) execute(tenant, p);
            } catch (RuntimeException e) {
                LOG.error("Automações da empresa {} falharam: {}", tenant, e.getClass().getName());
            }
        }
    }

    /** Fatos → execuções pendentes. Lotes inteiros de uma vez, para poder contar quantos casos cada lote traz. */
    private void match() {
        var events = db.sql("""
                select id, kind, subject_id, detail, automation_id, batch, created_at from automation_event where processed_at is null and batch in
                  (select batch from automation_event where processed_at is null group by batch order by min(id) limit 50) order by id for update""")
                .query(Event.class).list();
        if (events.isEmpty()) return;
        var automations = automations("where active");
        var matches = new HashMap<List<Object>, List<Event>>();
        for (var a : automations) {
            var candidates = events.stream().filter(e -> e.automationId() == null ? e.kind().equals(a.trigger().name()) && !e.createdAt().isBefore(a.activeSince()) : e.automationId().equals(a.id()))
                    .filter(e -> relevant(a, e)).toList();
            var allowed = employees(a, candidates);
            for (var e : candidates) if (allowed == null || allowed.contains(e.subjectId())) matches.computeIfAbsent(List.of(a, e.batch()), k -> new ArrayList<>()).add(e);
        }
        matches.forEach((key, list) -> {
            var a = (Automation) key.getFirst();
            if (list.size() > MAX_PER_BATCH) {
                insert(a, "batch:" + key.get(1), null, "SKIPPED", list.size() + " casos de uma só vez. Para não gerar um volume inesperado, a automação não roda acima de " + MAX_PER_BATCH + ".");
                warn(a.runAs(), a.id(), "A automação " + a.name() + " não rodou: eram " + list.size() + " casos de uma só vez.");
            } else for (var e : list) insert(a, e.automationId() != null ? e.subjectId() + ":" + e.detail() : "event:" + e.id(), e.subjectId(), "PENDING", null);
        });
        db.sql("update automation_event set processed_at = now() where id = any(:ids)").param("ids", events.stream().map(Event::id).toArray(Long[]::new)).update();
    }

    private void insert(Automation a, String dedupe, UUID subject, String status, String message) {
        db.sql("""
                insert into automation_run (tenant_id, automation_id, dedupe, subject_id, status, message, finished_at)
                values (ctx_tenant(), :automation, :dedupe, :subject, :status, :message, case when :status <> 'PENDING' then now() end) on conflict do nothing""")
                .param("automation", a.id()).param("dedupe", dedupe).param("subject", subject, java.sql.Types.OTHER).param("status", status).param("message", message).update();
    }

    private boolean relevant(Automation a, Event e) {
        var c = a.config();
        return switch (a.trigger()) {
            case EMPLOYEE_CHANGED -> e.detail().equals(c.field());
            case IMPORT_DONE -> !c.onlyProblems() || "PROBLEMS".equals(e.detail());
            case PROCESS_FINISHED -> (c.result() == null || c.result().isBlank() || c.result().equals(e.detail())) && (c.templateId() == null
                    || db.sql("select template_id from process where id = :id").param("id", e.subjectId()).query(UUID.class).optional().filter(c.templateId()::equals).isPresent());
            default -> true;
        };
    }

    /** As pessoas que atendem às condições agora. Nulo quando o gatilho não é sobre pessoas. */
    private Set<UUID> employees(Automation a, List<Event> events) {
        if (!a.trigger().aboutEmployee()) return null;
        var c = a.config();
        return new HashSet<>(db.sql("select id from employee where id = any(:ids)" + (c.department() == null ? "" : " and department_id = :department")
                        + (c.unit() == null ? "" : " and unit_id = :unit") + (c.position() == null ? "" : " and job_position_id = :position")
                        + (c.status() == null || c.status().isBlank() ? "" : " and " + PeopleFilter.SITUATION.replace("e.", "employee.") + " = :status"))
                .param("ids", events.stream().map(Event::subjectId).distinct().toArray(UUID[]::new)).param("department", c.department()).param("unit", c.unit())
                .param("position", c.position()).param("status", c.status()).query(UUID.class).list());
    }

    private void execute(UUID tenant, Pending p) {
        try {
            actAs.run(tenant, p.runAs(), () -> tx.executeWithoutResult(t -> {
                if (db.sql("select id from automation_run where id = :id and status = 'PENDING' for update skip locked").param("id", p.id()).query(UUID.class).optional().isEmpty()) return;
                assertMayManage();
                var a = automations("where id = :id", p.automationId()).getFirst();
                var done = new ArrayList<String>();
                var subject = subject(a.trigger(), p.subjectId());
                for (var action : a.actions()) done.add(perform(a, action, subject, p.subjectId()));
                finish(p.id(), "DONE", String.join(" ", done));
            }));
        } catch (RuntimeException e) {
            if (!(e instanceof ApiException)) LOG.error("Automação {} falhou: {}", p.automationId(), e.getClass().getName());
            tx.executeWithoutResult(t -> {
                scope.enter(null, tenant, false);
                String message = e instanceof ApiException ? e.getMessage() : "Erro inesperado.";
                finish(p.id(), "FAILED", message);
                warn(p.runAs(), p.automationId(), "Uma automação falhou: " + message);
            });
        }
    }

    private void finish(UUID run, String status, String message) {
        db.sql("update automation_run set status = :status, message = :message, finished_at = now() where id = :id").param("status", status).param("message", message).param("id", run).update();
    }

    /** No máximo um aviso por dia e automação. */
    private void warn(UUID user, UUID automation, String text) {
        notifications.sendOnce(user, "automation:" + automation + ":" + LocalDate.now(BRAZIL), text, "/automacoes/" + automation);
    }

    private String perform(Automation a, Rule.Action action, Subject subject, UUID fact) {
        return switch (action.type()) {
            case CREATE_TASK -> {
                // Uma conexão fora do ar falha a cada tentativa: a tarefa aberta na primeira já cobre as outras.
                String key = a.trigger() == Rule.Trigger.CONNECTOR_FAILED ? a.id() + ":" + fact + ":" + action.text() : null;
                if (key != null && db.sql("select exists (select 1 from task where automation_key = :key and status not in ('DONE', 'CANCELLED'))").param("key", key).query(Boolean.class).single())
                    yield "A tarefa da falha anterior continua aberta.";
                String origin = "Criada pela automação " + a.name() + ".";
                String description = action.description() == null || action.description().isBlank() ? origin : action.description().trim() + "\n\n" + origin;
                UUID task = tasks.create(new TaskService.Draft(action.text(), description, action.priority() == null ? TaskService.Priority.NORMAL : action.priority(),
                        db.sql("select to_business_day(brazil_today() + :days, 1, ctx_tenant(), (select unit_id from employee where id = :employee))")
                                .param("days", action.days()).param("employee", subject.employeeId(), java.sql.Types.OTHER).query(LocalDate.class).single(), null, action.assigneeId(), List.of(), List.of(), subject.employeeId(), false), null, null);
                if (key != null) db.sql("update task set automation_key = :key where id = :id").param("key", key).param("id", task).update();
                yield "Tarefa criada.";
            }
            case START_PROCESS -> {
                if (processes.alreadyOpen(action.templateId(), subject.employeeId())) yield "Já havia um processo igual em andamento para a pessoa.";
                processes.start(new ProcessController.Start(action.templateId(), a.trigger() == Rule.Trigger.MONTHLY ? monthly(action.templateId()) : null,
                        subject.employeeId(), action.assigneeId(), null, Map.of(), false));
                yield "Processo iniciado.";
            }
            case NOTIFY -> {
                notifications.send(action.users(), true, action.text(), subject.link(), subject.employeeId());
                yield "Aviso enviado.";
            }
        };
    }

    /** "Fechamento de folha 12/2026", para distinguir um mês do outro. */
    private String monthly(UUID template) {
        return db.sql("select name || to_char(brazil_today(), ' MM/YYYY') from process_template where id = :id").param("id", template).query(String.class).optional().orElse(null);
    }

    private Subject subject(Rule.Trigger trigger, UUID id) {
        return switch (trigger) {
            case EMPLOYEE_CREATED, EMPLOYEE_CHANGED, EMPLOYEE_DATE -> new Subject(id, "/pessoas/" + id);
            case IMPORT_DONE -> new Subject(null, "/integracoes/importacoes/" + id);
            case MONTHLY -> new Subject(null, "/tarefas");
            case DOCUMENT_DATE -> {
                UUID employee = employeeOf("document", id);
                yield new Subject(employee, employee == null ? "/documentos" : "/pessoas/" + employee);
            }
            case CONNECTOR_FAILED -> new Subject(null, "/integracoes/conexao/" + id);
            case TASK_OVERDUE -> new Subject(employeeOf("task", id), "/tarefas/" + id);
            case PROCESS_FINISHED -> new Subject(employeeOf("process", id), "/processos/" + id);
        };
    }

    private UUID employeeOf(String table, UUID id) {
        return db.sql("select employee_id from " + table + " where id = :id").param("id", id).query((rs, i) -> rs.getObject(1, UUID.class)).optional().orElse(null);
    }

    /** Uma automação vê a empresa toda e cria tarefas; quem a configura precisa poder as duas coisas. */
    static void assertMayManage() {
        var me = Actor.require();
        if (!me.can(Permission.AUTOMATIONS_MANAGE) || !me.can(Permission.TASKS_MANAGE) || !me.can(Permission.PEOPLE_VIEW) || !me.departmentIds().isEmpty() || !me.unitIds().isEmpty())
            throw ApiException.forbidden("Automações exigem acesso a pessoas e à gestão de tarefas da empresa toda.");
    }

    List<Automation> automations(String where, Object... id) {
        return db.sql("select * from automation " + where).param("id", id.length == 0 ? null : id[0], java.sql.Types.OTHER)
                .query((rs, i) -> new Automation(rs.getObject("id", UUID.class), rs.getString("name"), Rule.Trigger.valueOf(rs.getString("trigger")),
                        json.readValue(rs.getString("config"), Rule.Config.class), json.readValue(rs.getString("actions"), new TypeReference<>() {}),
                        rs.getObject("run_as", UUID.class), rs.getObject("active_since", java.time.OffsetDateTime.class))).list();
    }
}
