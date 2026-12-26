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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Modelos de processo e processos em andamento. Cada etapa é uma tarefa. */
@RestController
@Transactional
public class ProcessController {
    /** @param days prazo em dias corridos a partir do início do processo */
    public record Step(@NotBlank(message = "Toda etapa precisa de título.") @Size(max = 200) String title, @Size(max = 5000) String description,
                       @Min(0) @Max(3650) int days, UUID assigneeId, boolean approval) {}
    record CustomField(@NotBlank(message = "Todo campo precisa de nome.") @Size(max = 100) String label, boolean required) {}
    record Template(UUID id, String name, String description, boolean active, List<Step> steps, List<CustomField> fields) {}
    record TemplateBody(@NotBlank(message = "Dê um nome.") @Size(max = 120) String name, @Size(max = 1000) String description, boolean active,
                        @NotEmpty(message = "Inclua ao menos uma etapa.") @Size(max = 50) List<@Valid Step> steps, @Size(max = 30) List<@Valid CustomField> fields) {}
    /** @param assigneeId responsável pelas etapas que o modelo deixa em aberto */
    public record Start(@NotNull UUID templateId, @Size(max = 200) String name, UUID employeeId, UUID assigneeId, LocalDate startOn, Map<String, @Size(max = 1000) String> fields) {}
    record Row(UUID id, String name, String template, String status, UUID employeeId, String employee, String starter, OffsetDateTime startedAt,
               OffsetDateTime finishedAt, int steps, int done, LocalDate nextDue, boolean overdue) {}
    record Detail(Row process, Map<String, String> fields, List<TaskController.Row> steps) {}
    public record Created(UUID id) {}

    private final JdbcClient db;
    private final TaskService tasks;
    private final Audit audit;
    private final ObjectMapper json;

    ProcessController(JdbcClient db, TaskService tasks, Audit audit, ObjectMapper json) {
        this.db = db;
        this.tasks = tasks;
        this.audit = audit;
        this.json = json;
    }

    /** Processos (alias p) que a pessoa pode ver: os que têm etapa dela ou, com a permissão de gerenciar, todos. */
    static String visible() {
        return Actor.require().can(Permission.TASKS_MANAGE) ? "true"
                : "exists (select 1 from task v where v.process_id = p.id and (v.assignee_id = ctx_user() or v.created_by = ctx_user() or ctx_user() = any(v.participants)))";
    }

    private static String select() {
        String seen = Actor.require().can(Permission.PEOPLE_VIEW) ? "true" + PeopleFilter.scope() : "false";
        return """
                select p.id, p.name, pt.name as template, p.status, e.id as employee_id, e.full_name as employee, m.display_name as starter, p.started_at, p.finished_at, s.*
                from process p left join process_template pt on pt.id = p.template_id left join membership m on m.user_id = p.started_by
                cross join lateral (select count(*) as steps, count(*) filter (where t.status in ('DONE', 'CANCELLED')) as done,
                    min(t.due_on) filter (where t.status not in ('DONE', 'CANCELLED')) as next_due,
                    coalesce(bool_or(t.status not in ('DONE', 'CANCELLED') and t.due_on < (now() at time zone 'America/Sao_Paulo')::date), false) as overdue
                    from task t where t.process_id = p.id) s
                left join employee e on e.id = p.employee_id and""" + " " + seen;
    }

    @GetMapping("/api/processes")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @Transactional(readOnly = true)
    public List<Row> list(@RequestParam(defaultValue = "false") boolean closed, @RequestParam(required = false) UUID employee) {
        return db.sql(select() + " where (p.status <> 'OPEN') = :closed and (cast(:employee as uuid) is null or e.id = cast(:employee as uuid)) and " + visible()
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
        String fields = db.sql("select fields from process where id = :id").param("id", id).query(String.class).single();
        return new Detail(row, json.readValue(fields, new TypeReference<>() {}), steps);
    }

    @PostMapping("/api/processes")
    @PreAuthorize("hasAuthority('TASKS_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created start(@Valid @RequestBody Start body) {
        var template = templates("where id = :id and active", body.templateId()).stream().findFirst().orElseThrow(() -> ApiException.invalid("Escolha um modelo ativo."));
        tasks.assertEmployee(body.employeeId());
        var values = new LinkedHashMap<String, String>();
        for (var field : template.fields()) {
            String value = body.fields() == null ? null : body.fields().get(field.label());
            if (value != null && !value.isBlank()) values.put(field.label(), value.trim());
            else if (field.required()) throw ApiException.invalid("Preencha " + field.label() + ".");
        }
        String name = body.name() == null || body.name().isBlank() ? template.name() : body.name().trim();
        UUID id = db.sql("""
                insert into process (tenant_id, template_id, name, employee_id, fields, started_by)
                values (ctx_tenant(), :template, :name, cast(:employee as uuid), cast(:fields as jsonb), ctx_user()) returning id""")
                .param("template", template.id()).param("name", name).param("employee", body.employeeId() == null ? null : body.employeeId().toString())
                .param("fields", json.writeValueAsString(values)).query(UUID.class).single();
        var start = body.startOn() == null ? LocalDate.now(TaskService.BRAZIL) : body.startOn();
        UUID fallback = body.assigneeId() == null ? Actor.require().userId() : body.assigneeId();
        int step = 0;
        for (var s : template.steps()) tasks.create(new TaskService.Draft(s.title(), s.description(), TaskService.Priority.NORMAL, start.plusDays(s.days()), null,
                s.assigneeId() == null ? fallback : s.assigneeId(), List.of(), List.of(), body.employeeId(), s.approval()), id, ++step);
        audit.record("PROCESS_STARTED", "PROCESS", id, Map.of("name", name));
        tasks.announceNext(id);
        return new Created(id);
    }

    @PostMapping("/api/processes/{id}/cancel")
    @PreAuthorize("hasAuthority('TASKS_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable UUID id) {
        String name = db.sql("update process set status = 'CANCELLED', finished_at = now() where id = :id and status = 'OPEN' returning name").param("id", id)
                .query(String.class).optional().orElseThrow(ApiException::notFound);
        tasks.closeRemaining(id, null);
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
                insert into process_template (tenant_id, name, description, active, steps, fields)
                values (ctx_tenant(), :name, :description, :active, cast(:steps as jsonb), cast(:fields as jsonb)) returning id""", null, body));
    }

    /** Processos já iniciados não mudam. */
    @PutMapping("/api/process-templates/{id}")
    @PreAuthorize("hasAuthority('TASKS_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable UUID id, @Valid @RequestBody TemplateBody body) {
        save("""
                update process_template set name = :name, description = :description, active = :active, steps = cast(:steps as jsonb), fields = cast(:fields as jsonb)
                where id = :id returning id""", id, body);
    }

    private UUID save(String sql, UUID id, TemplateBody body) {
        var fields = body.fields() == null ? List.<CustomField>of() : body.fields();
        if (fields.stream().map(f -> f.label().trim().toLowerCase()).distinct().count() < fields.size()) throw ApiException.invalid("Há campos com o mesmo nome.");
        try {
            UUID saved = db.sql(sql).param("id", id, java.sql.Types.OTHER).param("name", body.name().trim()).param("description", body.description() == null ? "" : body.description().trim())
                    .param("active", body.active()).param("steps", json.writeValueAsString(body.steps())).param("fields", json.writeValueAsString(fields))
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
                        json.readValue(rs.getString("steps"), new TypeReference<>() {}), json.readValue(rs.getString("fields"), new TypeReference<>() {}))).list();
    }
}
