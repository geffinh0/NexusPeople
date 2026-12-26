package com.nexuspeople.operations;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Modelos de processo e processos em andamento. Cada etapa é uma tarefa. */
@RestController
@Transactional
public class ProcessController {
    /** De onde o prazo é contado. Sem a data da pessoa, vale o início do processo. */
    public enum Anchor { START, HIRED_ON, TERMINATED_ON }
    /**
     * @param days   dias corridos a partir da âncora; negativo, antes dela. Prazo em dia sem expediente passa para o útil seguinte ou, antes da âncora, o anterior
     * @param strict prazo que não pode passar da data, como os legais: em dia sem expediente, antecipa. Sem escolha, vale para o que conta do desligamento
     */
    public record Step(@NotBlank(message = "Toda etapa precisa de título.") @Size(max = 200) String title, @Size(max = 5000) String description,
                       @Min(-365) @Max(3650) int days, UUID assigneeId, boolean approval, Anchor anchor, Boolean strict) {
        public Step {
            anchor = anchor == null ? Anchor.START : anchor;
            strict = strict == null ? anchor == Anchor.TERMINATED_ON : strict;
        }
    }
    /** @param restricted só gestão, quem pediu e quem aprova veem o valor */
    record CustomField(@NotBlank(message = "Todo campo precisa de nome.") @Size(max = 100) String label, boolean required, boolean restricted) {}
    record Template(UUID id, String name, String description, boolean active, List<Step> steps, List<CustomField> fields, UUID requestAssigneeId,
                    List<UUID> requiredDocuments) {}
    /** @param requestAssigneeId preenchido, o modelo aceita pedidos de qualquer pessoa com acesso a tarefas, e esta cuida das etapas sem responsável */
    record TemplateBody(@NotBlank(message = "Dê um nome.") @Size(max = 120) String name, @Size(max = 1000) String description, boolean active,
                        @NotEmpty(message = "Inclua ao menos uma etapa.") @Size(max = 50) List<@Valid Step> steps, @Size(max = 30) List<@Valid CustomField> fields,
                        UUID requestAssigneeId, @Size(max = 20) List<@NotNull UUID> requiredDocuments) {}
    record Requestable(UUID id, String name, String description, List<CustomField> fields) {}
    /**
     * @param assigneeId responsável pelas etapas que o modelo deixa em aberto
     * @param repeat     inicia mesmo que já haja um processo igual aberto para a pessoa
     */
    public record Start(@NotNull UUID templateId, @Size(max = 200) String name, UUID employeeId, UUID assigneeId, LocalDate startOn, Map<String, @Size(max = 1000) String> fields,
                        boolean repeat) {}
    /** @param repeat a pessoa viu que já há um pedido igual e quer outro */
    record Request(@NotNull UUID templateId, UUID employeeId, Map<String, @Size(max = 1000) String> fields, boolean repeat) {}
    record Person(@NotNull UUID employeeId) {}
    record Row(UUID id, String name, UUID templateId, String template, String status, UUID employeeId, String employee, String starter, OffsetDateTime startedAt,
               OffsetDateTime finishedAt, int steps, int done, LocalDate nextDue, boolean overdue) {}
    /**
     * @param hidden           quantos campos existem e não são mostrados a quem consulta
     * @param missingDocuments o que ainda falta anexar para o processo poder ser concluído
     * @param decisions        aprovações e recusas com o motivo, também para quem pediu e não abre as etapas
     * @param canWithdraw      quem pediu pode desistir enquanto ninguém concluiu nem decidiu nada
     */
    record Detail(Row process, Map<String, String> fields, int hidden, List<TaskController.Row> steps, List<MissingDocument> missingDocuments, List<TaskController.Event> decisions,
                  List<TaskController.Event> comments, boolean canWithdraw) {}
    record Comment(@NotBlank(message = "Escreva a mensagem.") @Size(max = 5000) String body) {}
    record MissingDocument(UUID categoryId, String name) {}

    /** Quem pediu e o que foi informado, sem os campos restritos para quem só cuida de uma etapa comum. */
    record Data(String template, UUID startedBy, String starter, Map<String, String> fields, int hidden) {
        static Data of(JdbcClient db, ObjectMapper json, UUID id) {
            return db.sql("""
                    select p.fields, p.restricted || array(select f ->> 'label' from jsonb_array_elements(pt.fields) f where (f ->> 'restricted')::boolean) as restricted, p.started_by, m.display_name as starter, pt.name as template,
                           exists (select 1 from task t where t.process_id = p.id and t.approval and """ + " " + TaskService.RESPONSIBLE + """
                           ) as approver
                    from process p left join process_template pt on pt.id = p.template_id left join membership m on m.user_id = p.started_by where p.id = :id""")
                    .param("id", id).query((rs, i) -> {
                        Map<String, String> fields = json.readValue(rs.getString("fields"), new TypeReference<LinkedHashMap<String, String>>() {});
                        int all = fields.size();
                        var me = Actor.require();
                        UUID starter = rs.getObject("started_by", UUID.class);
                        if (!me.can(Permission.TASKS_MANAGE) && !rs.getBoolean("approver") && !me.userId().equals(starter))
                            fields.keySet().removeAll(List.of((String[]) rs.getArray("restricted").getArray()));
                        return new Data(rs.getString("template"), starter, rs.getString("starter"), fields, all - fields.size());
                    }).single();
        }
    }
    public record Created(UUID id) {}

    private final JdbcClient db;
    private final TaskService tasks;
    private final Notifications notifications;
    private final Audit audit;
    private final ObjectMapper json;

    ProcessController(JdbcClient db, TaskService tasks, Notifications notifications, Audit audit, ObjectMapper json) {
        this.db = db;
        this.tasks = tasks;
        this.notifications = notifications;
        this.audit = audit;
        this.json = json;
    }

    /** Processos (alias p) que a pessoa pode ver: os que pediu, os que têm etapa dela ou, com a permissão de gerenciar, todos. */
    public static String visible() {
        return Actor.require().can(Permission.TASKS_MANAGE) ? "true"
                : "(p.started_by = ctx_user() or exists (select 1 from task t where t.process_id = p.id and (" + TaskService.RESPONSIBLE + " or ctx_user() = any(t.participants))))";
    }

    private static String select() {
        String seen = Actor.require().can(Permission.PEOPLE_VIEW) ? "true" + PeopleFilter.scope() : "false";
        return """
                select p.id, p.name, p.template_id, pt.name as template, p.status, e.id as employee_id, e.full_name as employee, m.display_name as starter, p.started_at, p.finished_at, s.*
                from process p left join process_template pt on pt.id = p.template_id left join membership m on m.user_id = p.started_by
                cross join lateral (select count(*) as steps, count(*) filter (where t.status = 'DONE') as done,
                    min(t.due_on) filter (where t.status not in ('DONE', 'CANCELLED')) as next_due,
                    coalesce(bool_or(t.status not in ('DONE', 'CANCELLED') and t.due_on < (now() at time zone 'America/Sao_Paulo')::date), false) as overdue
                    from task t where t.process_id = p.id) s
                left join employee e on e.id = p.employee_id and""" + " " + seen;
    }

    @GetMapping("/api/processes")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @Transactional(readOnly = true)
    public List<Row> list(@RequestParam(defaultValue = "false") boolean closed, @RequestParam(required = false) UUID employee, @RequestParam(defaultValue = "false") boolean mine) {
        return db.sql(select() + " where (p.status <> 'OPEN') = :closed and (cast(:employee as uuid) is null or e.id = cast(:employee as uuid)) and " + visible() + (mine ? " and p.started_by = ctx_user()" : "")
                + " order by " + (closed ? "p.finished_at desc" : "s.next_due nulls last, p.started_at") + " limit 200")
                .params(PeopleFilter.scopeParams()).param("closed", closed).param("employee", employee == null ? null : employee.toString()).query(Row.class).list();
    }

    @GetMapping("/api/processes/{id}")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @Transactional(readOnly = true)
    public Detail get(@PathVariable UUID id) {
        var row = db.sql(select() + " where p.id = :id and " + visible()).params(PeopleFilter.scopeParams()).param("id", id).query(Row.class).optional()
                .orElseThrow(ApiException::notFound);
        // Quem participa de uma etapa vê o andamento das demais.
        var steps = db.sql(TaskController.select() + " where t.process_id = :id order by t.step").params(PeopleFilter.scopeParams()).param("id", id)
                .query(TaskController.Row.class).list();
        var data = Data.of(db, json, id);
        return new Detail(row, data.fields(), data.hidden(), steps,
                db.sql("select category_id, name from missing_documents(:id)").param("id", id).query(MissingDocument.class).list(),
                db.sql("select e.kind, t.title || case when e.body <> '' then ': ' || e.body else '' end as body, coalesce(m.display_name, 'Sistema') as actor, e.created_at from task_event e join task t on t.id = e.task_id"
                        + " left join membership m on m.user_id = e.actor_id where t.process_id = :id and e.kind in ('APPROVED', 'REJECTED') order by e.id").param("id", id).query(TaskController.Event.class).list(),
                db.sql("select 'COMMENT' as kind, c.body, coalesce(m.display_name, 'Sistema') as actor, c.created_at from process_comment c left join membership m on m.user_id = c.actor_id where c.process_id = :id order by c.id")
                        .param("id", id).query(TaskController.Event.class).list(),
                row.status().equals("OPEN") && data.startedBy().equals(Actor.require().userId()) && !started(id));
    }

    /** Alguém já concluiu ou decidiu alguma etapa. */
    private boolean started(UUID id) {
        return db.sql("select exists (select 1 from task where process_id = :id and (status = 'DONE' or decision is not null))").param("id", id).query(Boolean.class).single();
    }

    @PostMapping("/api/processes/{id}/comments")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void comment(@PathVariable UUID id, @Valid @RequestBody Comment body) {
        record Head(String name, UUID startedBy, UUID employeeId) {}
        var p = db.sql("select p.name, p.started_by, p.employee_id from process p where p.id = :id and " + visible()).param("id", id).query(Head.class).optional().orElseThrow(ApiException::notFound);
        db.sql("insert into process_comment (tenant_id, process_id, actor_id, body) values (ctx_tenant(), :id, ctx_user(), :body)").param("id", id).param("body", body.body().strip()).update();
        // Quem pediu e quem tem etapa aberta.
        var people = new ArrayList<>(db.sql("select assignee_id from task where process_id = :id and assignee_id is not null and status not in ('DONE', 'CANCELLED')").param("id", id).query(UUID.class).list());
        people.add(p.startedBy());
        notifications.send(people, false, Actor.require().name() + " escreveu em " + p.name(), "/processos/" + id, p.employeeId());
    }

    /** Desistir do próprio pedido, enquanto ninguém trabalhou nele. */
    @PostMapping("/api/requests/{id}/withdraw")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(@PathVariable UUID id) {
        if (db.sql("select p.id from process p where p.id = :id and p.status = 'OPEN' and p.started_by = ctx_user() for update").param("id", id).query(UUID.class).optional().isEmpty()) throw ApiException.notFound();
        if (started(id)) throw ApiException.conflict("Este pedido já está em andamento. Escreva na conversa para combinar o cancelamento.");
        close(id);
    }

    @PostMapping("/api/processes")
    @PreAuthorize("hasAuthority('TASKS_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created start(@Valid @RequestBody Start body) { return begin(body, Actor.require().userId()); }

    /** Modelos que aceitam pedidos. */
    @GetMapping("/api/requests")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @Transactional(readOnly = true)
    public List<Requestable> requestable() {
        return templates("where active and request_assignee_id is not null and cast(:id as uuid) is null", null).stream()
                .map(t -> new Requestable(t.id(), t.name(), t.description(), t.fields())).toList();
    }

    /** Pedido ao RH: quem pede acompanha e vê o que informou, mas quem cuida das etapas é a pessoa definida no modelo. */
    @PostMapping("/api/requests")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created request(@Valid @RequestBody Request body) {
        var template = templates("where id = :id and active and request_assignee_id is not null", body.templateId()).stream().findFirst()
                .orElseThrow(() -> ApiException.invalid("Este modelo não aceita pedidos."));
        return begin(new Start(template.id(), null, body.employeeId(), null, null, body.fields(), body.repeat()), template.requestAssigneeId());
    }

    /** Há um processo igual em andamento para a pessoa? */
    public boolean alreadyOpen(UUID templateId, UUID employeeId) {
        return employeeId != null && db.sql("select exists (select 1 from process where template_id = :template and employee_id = :employee and status = 'OPEN')")
                .param("template", templateId).param("employee", employeeId).query(Boolean.class).single();
    }

    private Created begin(Start body, UUID owner) {
        var template = templates("where id = :id and active", body.templateId()).stream().findFirst().orElseThrow(() -> ApiException.invalid("Escolha um modelo ativo."));
        tasks.assertEmployee(body.employeeId());
        if (!body.repeat() && alreadyOpen(template.id(), body.employeeId()))
            throw ApiException.conflict("Já existe um processo de " + template.name() + " em andamento para esta pessoa. Confirme se quiser iniciar outro.");
        var values = new LinkedHashMap<String, String>();
        for (var field : template.fields()) {
            String value = body.fields() == null ? null : body.fields().get(field.label());
            if (value != null && !value.isBlank()) values.put(field.label(), value.trim());
            else if (field.required()) throw ApiException.invalid("Preencha " + field.label() + ".");
        }
        String name = body.name() == null || body.name().isBlank() ? template.name() : TaskService.clean(body.name());
        UUID id = db.sql("""
                insert into process (tenant_id, template_id, name, employee_id, fields, restricted, required_documents, started_by, automatic)
                values (ctx_tenant(), :template, :name, cast(:employee as uuid), cast(:fields as json), :restricted, :documents, ctx_user(), :automatic) returning id""")
                .param("template", template.id()).param("name", name).param("employee", body.employeeId() == null ? null : body.employeeId().toString())
                .param("restricted", template.fields().stream().filter(CustomField::restricted).map(CustomField::label).toArray(String[]::new))
                .param("automatic", Actor.isRoutine()).param("documents", template.requiredDocuments().toArray(UUID[]::new)).param("fields", json.writeValueAsString(values)).query(UUID.class).single();
        var start = body.startOn() == null ? LocalDate.now(TaskService.BRAZIL) : body.startOn();
        UUID fallback = body.assigneeId() == null ? owner : body.assigneeId();
        int step = 0;
        for (var s : template.steps()) {
            UUID task = tasks.create(new TaskService.Draft(s.title(), s.description(), TaskService.Priority.NORMAL, due(s, start, body.employeeId()), null,
                    s.assigneeId() == null ? fallback : s.assigneeId(), List.of(), List.of(), body.employeeId(), s.approval()), id, ++step);
            // Se a admissão ou o desligamento mudar de data, o prazo acompanha.
            if (s.anchor() != Anchor.START) db.sql("update task set due_anchor = :anchor, due_days = :days, due_strict = :strict where id = :id")
                    .param("anchor", s.anchor().name()).param("days", s.days()).param("strict", s.strict()).param("id", task).update();
        }
        audit.record("PROCESS_STARTED", "PROCESS", id, Map.of("name", name));
        tasks.announceReleased(id, "start:" + id);
        return new Created(id);
    }

    /** Nunca antes do início: um processo aberto em cima da hora já nasceria atrasado. */
    private LocalDate due(Step step, LocalDate start, UUID employee) {
        return db.sql("""
                select step_due(coalesce((select case :anchor when 'HIRED_ON' then e.hired_on when 'TERMINATED_ON' then effective_termination(e.hired_on, e.terminated_on) end
                    from employee e where e.id = :employee), cast(:start as date)), :days, :strict, cast(:start as date), ctx_tenant(), (select unit_id from employee where id = :employee))""")
                .param("anchor", step.anchor().name()).param("employee", employee, java.sql.Types.OTHER).param("start", start).param("days", step.days()).param("strict", step.strict())
                .query(LocalDate.class).single();
    }

    /** Uma admissão começa antes de a pessoa existir no cadastro; quando ela passa a existir, o processo é ligado a ela. */
    @PutMapping("/api/processes/{id}/employee")
    @PreAuthorize("hasAuthority('TASKS_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void link(@PathVariable UUID id, @Valid @RequestBody Person body) {
        tasks.assertEmployee(body.employeeId());
        String name = db.sql("update process set employee_id = :employee where id = :id returning name").param("employee", body.employeeId()).param("id", id)
                .query(String.class).optional().orElseThrow(ApiException::notFound);
        db.sql("update task set employee_id = :employee where process_id = :id").param("employee", body.employeeId()).param("id", id).update();
        db.sql("update document set employee_id = :employee where process_id = :id").param("employee", body.employeeId()).param("id", id).update();
        db.sql("select reschedule_tasks(:employee)").param("employee", body.employeeId()).query().listOfRows(); // agora há uma data para contar
        audit.record("PROCESS_LINKED", "PROCESS", id, Map.of("name", name));
    }

    @PostMapping("/api/processes/{id}/cancel")
    @PreAuthorize("hasAuthority('TASKS_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable UUID id) { close(id); }

    private void close(UUID id) {
        String name = db.sql("update process set status = 'CANCELLED', finished_at = now() where id = :id and status = 'OPEN' returning name").param("id", id)
                .query(String.class).optional().orElseThrow(ApiException::notFound);
        tasks.closeRemaining(id, null, "Processo cancelado: ");
        audit.record("PROCESS_CANCELLED", "PROCESS", id, Map.of("name", name));
    }

    @GetMapping("/api/process-templates")
    @PreAuthorize("hasAuthority('TASKS_MANAGE')")
    @Transactional(readOnly = true)
    public List<Template> list() { return templates("where cast(:id as uuid) is null", null); }

    @PostMapping("/api/process-templates")
    @PreAuthorize("hasAuthority('TASKS_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(@Valid @RequestBody TemplateBody body) {
        return new Created(save("""
                insert into process_template (tenant_id, name, description, active, steps, fields, request_assignee_id, required_documents)
                values (ctx_tenant(), :name, :description, :active, cast(:steps as jsonb), cast(:fields as jsonb), :request, :documents) returning id""", null, body));
    }

    /** Processos já iniciados não mudam. */
    @PutMapping("/api/process-templates/{id}")
    @PreAuthorize("hasAuthority('TASKS_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable UUID id, @Valid @RequestBody TemplateBody body) {
        save("""
                update process_template set name = :name, description = :description, active = :active, steps = cast(:steps as jsonb), fields = cast(:fields as jsonb),
                    request_assignee_id = :request, required_documents = :documents where id = :id returning id""", id, body);
    }

    private UUID save(String sql, UUID id, TemplateBody body) {
        var fields = body.fields() == null ? List.<CustomField>of() : body.fields();
        if (fields.stream().map(f -> f.label().trim().toLowerCase()).distinct().count() < fields.size()) throw ApiException.invalid("Há campos com o mesmo nome.");
        var documents = body.requiredDocuments() == null ? List.<UUID>of() : body.requiredDocuments().stream().distinct().toList();
        if (!documents.isEmpty() && db.sql("select count(*) from document_category where id = any(:ids)").param("ids", documents.toArray(UUID[]::new)).query(Long.class).single() != documents.size())
            throw ApiException.invalid("Escolha categorias de documento que existam.");
        if (body.requestAssigneeId() != null) tasks.assertPeople(body.requestAssigneeId(), null);
        for (var step : body.steps()) if (step.approval() && (step.assigneeId() != null || body.requestAssigneeId() != null))
            tasks.assertApprover(step.assigneeId() == null ? body.requestAssigneeId() : step.assigneeId());
        if (id != null && fields.stream().anyMatch(CustomField::required)) {
            var users = db.sql("select name from automation where active and exists (select 1 from jsonb_array_elements(actions) x where x ->> 'templateId' = :id)")
                    .param("id", id.toString()).query(String.class).list();
            if (!users.isEmpty()) throw ApiException.conflict("Um campo obrigatório impediria a automação " + String.join(", ", users) + " de iniciar este processo. Deixe os campos opcionais ou desative a automação.");
        }
        try {
            UUID saved = db.sql(sql).param("id", id, java.sql.Types.OTHER).param("name", body.name().trim()).param("description", body.description() == null ? "" : body.description().trim())
                    .param("documents", documents.toArray(UUID[]::new)).param("request", body.requestAssigneeId(), java.sql.Types.OTHER).param("active", body.active()).param("steps", json.writeValueAsString(body.steps())).param("fields", json.writeValueAsString(fields))
                    .query(UUID.class).optional().orElseThrow(ApiException::notFound);
            audit.record("PROCESS_TEMPLATE_SAVED", "PROCESS_TEMPLATE", saved, Map.of("name", body.name().trim()));
            return saved;
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("Já existe um modelo com este nome.");
        }
    }

    private List<Template> templates(String where, UUID id) {
        return db.sql("select * from process_template " + where + " order by active desc, lower(name)").param("id", id == null ? null : id, java.sql.Types.OTHER)
                .query((rs, i) -> new Template(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("description"), rs.getBoolean("active"),
                        json.readValue(rs.getString("steps"), new TypeReference<>() {}), json.readValue(rs.getString("fields"), new TypeReference<>() {}),
                        rs.getObject("request_assignee_id", UUID.class), List.of((UUID[]) rs.getArray("required_documents").getArray()))).list();
    }
}
