package com.nexuspeople.operations;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.shared.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/tasks")
@Transactional
public class TaskController {
    private static final int PAGE_SIZE = 50;
    private static final String OPEN = "t.status not in ('DONE', 'CANCELLED')";

    /** @param employee nulo também quando quem consulta não pode ver o colaborador */
    record Row(UUID id, String title, String status, String priority, LocalDate dueOn, boolean overdue, boolean approval, String decision, boolean blocked,
               UUID assigneeId, String assignee, UUID employeeId, String employee, UUID processId, String process, Integer step, int items, int itemsDone, boolean canOpen) {}
    record Page(List<Row> items, long total) {}
    record Event(String kind, String body, String actor, OffsetDateTime createdAt) {}
    record Detail(Row task, String description, String recurrence, UUID createdBy, String creator, OffsetDateTime createdAt, List<UUID> participants,
                  List<TaskService.Item> items, List<Event> events, boolean canEdit, boolean canWork, boolean canDecide, boolean ownRequest, boolean covering, Context process) {}
    /** O que quem trabalha em uma etapa precisa saber do processo. openBefore: etapas anteriores ainda abertas. */
    record Context(String template, UUID startedBy, String starter, Map<String, String> fields, int hidden, List<String> openBefore) {}
    record Load(UUID id, String name, long open, long overdue, long week) {}
    /** @param decides pode ser responsável por uma aprovação */
    record Person(UUID id, String name, boolean decides) {}
    record Summary(long mine, long overdue, long today, long approvals, long processes) {}
    record Created(UUID id) {}
    record StatusChange(@NotNull TaskService.Status status, boolean stop) {}
    record Decision(boolean approved, @Size(max = 2000) String comment) {}
    record Comment(@NotBlank(message = "Escreva o comentário.") @Size(max = 5000) String body) {}

    private final JdbcClient db;
    private final TaskService tasks;
    private final ObjectMapper json;

    TaskController(JdbcClient db, TaskService tasks, ObjectMapper json) {
        this.db = db;
        this.tasks = tasks;
        this.json = json;
    }

    static String select() {
        String seen = Actor.require().can(Permission.PEOPLE_VIEW) ? "true" + PeopleFilter.scope() : "false";
        return "select t.id, t.title, t.status, t.priority, t.due_on, " + OPEN + " and coalesce(t.due_on < (now() at time zone 'America/Sao_Paulo')::date, false) as overdue, t.approval, t.decision, "
                + TaskService.BLOCKED + " as blocked, t.assignee_id, m.display_name as assignee, e.id as employee_id, e.full_name as employee, t.process_id, p.name as process, t.step,"
                + " jsonb_array_length(t.items) as items, (select count(*) from jsonb_array_elements(t.items) i where (i->>'done')::boolean) as items_done, " + TaskService.visible() + " as can_open"
                + " from task t left join membership m on m.user_id = t.assignee_id left join process p on p.id = t.process_id left join employee e on e.id = t.employee_id and " + seen;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @Transactional(readOnly = true)
    public Page list(@RequestParam(defaultValue = "mine") String scope, @RequestParam(defaultValue = "open") String state, @RequestParam(defaultValue = "false") boolean overdue, @RequestParam(defaultValue = "false") boolean approval,
                     @RequestParam(required = false) UUID assignee, @RequestParam(required = false) UUID employee, @RequestParam(required = false) LocalDate from,
                     @RequestParam(required = false) LocalDate to, @RequestParam(defaultValue = "0") int page) {
        var where = new StringBuilder(" where ").append(TaskService.visible());
        var params = PeopleFilter.scopeParams();
        if (scope.equals("mine")) where.append(" and ").append(TaskService.RESPONSIBLE);
        if (state.equals("open")) where.append(" and ").append(OPEN);
        if (state.equals("closed")) where.append(" and not ").append(OPEN);
        if (overdue) where.append(" and t.due_on < (now() at time zone 'America/Sao_Paulo')::date");
        if (approval) where.append(" and t.approval");
        if (assignee != null) { where.append(" and t.assignee_id = :assignee"); params.put("assignee", assignee); }
        if (employee != null) { where.append(" and t.employee_id = :employee"); params.put("employee", employee); }
        if (from != null) { where.append(" and t.due_on >= :from"); params.put("from", from); }
        if (to != null) { where.append(" and t.due_on <= :to"); params.put("to", to); }
        long total = db.sql("select count(*) from task t" + where).params(params).query(Long.class).single();
        // O calendário pede um mês inteiro de uma vez.
        int size = from != null && to != null ? 1000 : PAGE_SIZE;
        var items = db.sql(select() + where + " order by " + (state.equals("closed") ? "t.finished_at desc" : "t.due_on nulls last,"
                + " array_position(array['URGENT', 'HIGH', 'NORMAL', 'LOW'], t.priority), t.created_at") + ", t.id limit " + size + " offset :offset")
                .params(params).param("offset", (long) Math.max(page, 0) * size).query(Row.class).list();
        return new Page(items, total);
    }

    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @Transactional(readOnly = true)
    public Summary summary() {
        return db.sql("""
                select count(*) as mine, count(*) filter (where t.due_on < d.today) as overdue, count(*) filter (where t.due_on = d.today) as today,
                       count(*) filter (where t.approval) as approvals,
                       (select count(*) from process p where p.status = 'OPEN' and""" + " " + ProcessController.visible() + """
                       ) as processes
                from task t cross join (select (now() at time zone 'America/Sao_Paulo')::date as today) d
                where""" + " " + TaskService.RESPONSIBLE + " and " + OPEN).query(Summary.class).single();
    }

    /** Quem pode receber tarefas. */
    @GetMapping("/people")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @Transactional(readOnly = true)
    public List<Person> people() {
        return db.sql("""
                select m.user_id as id, m.display_name as name, 'APPROVALS_DECIDE' = any(r.permissions) as decides from membership m join role r on r.id = m.role_id
                where m.status <> 'DISABLED' and 'TASKS_USE' = any(r.permissions) order by lower(m.display_name)""").query(Person.class).list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @Transactional(readOnly = true)
    public Detail get(@PathVariable UUID id) {
        var row = db.sql(select() + " where t.id = :id and " + TaskService.visible()).params(PeopleFilter.scopeParams()).param("id", id).query(Row.class).optional()
                .orElseThrow(ApiException::notFound);
        var events = db.sql("""
                select e.kind, e.body, coalesce(m.display_name, 'Sistema') as actor, e.created_at from task_event e
                left join membership m on m.user_id = e.actor_id where e.task_id = :id order by e.id""").param("id", id).query(Event.class).list();
        var context = row.processId() == null ? null : context(row);
        var me = Actor.require();
        boolean manages = me.can(Permission.TASKS_MANAGE);
        return db.sql("""
                select t.description, t.recurrence, t.created_by, coalesce(m.display_name, 'Administrador geral') as creator, t.created_at, t.participants, t.items,
                       """ + " " + TaskService.SELF_APPROVAL + """
                        as own_request,""" + " " + TaskService.COVERED + """
                        as covering from task t left join membership m on m.user_id = t.created_by where t.id = :id""").param("id", id).query((rs, i) -> {
            UUID creator = rs.getObject("created_by", UUID.class);
            boolean responsible = me.userId().equals(row.assigneeId()), covering = rs.getBoolean("covering"), open = !row.status().equals("DONE") && !row.status().equals("CANCELLED");
            return new Detail(row, rs.getString("description"), rs.getString("recurrence"), creator, rs.getString("creator"), rs.getObject("created_at", OffsetDateTime.class),
                    Arrays.asList((UUID[]) rs.getArray("participants").getArray()), json.readValue(rs.getString("items"), new TypeReference<>() {}), events,
                    open && (manages || row.processId() == null && me.userId().equals(creator)),
                    row.decision() == null && (manages || responsible || row.processId() == null && me.userId().equals(creator)),
                    open && row.approval() && (responsible || covering) && !row.blocked() && me.can(Permission.APPROVALS_DECIDE), rs.getBoolean("own_request"), covering && !responsible, context);
        }).single();
    }

    private Context context(Row task) {
        var data = ProcessController.Data.of(db, json, task.processId());
        var before = db.sql("select title from task where process_id = :process and step < :step and status not in ('DONE', 'CANCELLED') order by step")
                .param("process", task.processId()).param("step", task.step()).query(String.class).list();
        return new Context(data.template(), data.startedBy(), data.starter(), data.fields(), data.hidden(), before);
    }

    /** Quanto cada pessoa tem em aberto. */
    @GetMapping("/workload")
    @PreAuthorize("hasAuthority('TASKS_MANAGE')")
    @Transactional(readOnly = true)
    public List<Load> workload() {
        return db.sql("select m.user_id as id, m.display_name as name, count(*) as open, count(*) filter (where t.due_on < brazil_today()) as overdue,"
                + " count(*) filter (where t.due_on between brazil_today() and brazil_today() + 7) as week from task t join membership m on m.user_id = t.assignee_id where " + OPEN
                + " group by 1, 2 order by overdue desc, open desc, lower(m.display_name)").query(Load.class).list();
    }

    @PostMapping("/{id}/items/{index}")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void check(@PathVariable UUID id, @PathVariable int index, @Valid @RequestBody TaskService.Item body) { tasks.check(id, index, body); }

    @PostMapping
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(@Valid @RequestBody TaskService.Draft body) { return new Created(tasks.create(body, null, null)); }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable UUID id, @Valid @RequestBody TaskService.Draft body) { tasks.update(id, body); }

    @PutMapping("/{id}/items")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void items(@PathVariable UUID id, @RequestBody @Size(max = 50) List<TaskService.@Valid Item> body) { tasks.items(id, body); }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void status(@PathVariable UUID id, @Valid @RequestBody StatusChange body) { tasks.status(id, body.status(), body.stop()); }

    @PostMapping("/{id}/decision")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void decide(@PathVariable UUID id, @Valid @RequestBody Decision body) { tasks.decide(id, body.approved(), body.comment()); }

    @PostMapping("/{id}/comments")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void comment(@PathVariable UUID id, @Valid @RequestBody Comment body) { tasks.comment(id, body.body()); }
}
