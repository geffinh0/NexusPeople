package com.nexuspeople.datahub;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/people")
@Transactional
public class PeopleController {
    static final int PAGE_SIZE = 50;
    static final String MASK = "••••••";

    record Row(UUID id, String fullName, String status, LocalDate hiredOn, String department, String unit, String position,
               int conflicts, int sources, OffsetDateTime updatedAt, String missing, String differs) {}
    /** @param away por que não vem nesse dia; nulo quando é esperada */
    record Expected(UUID id, String fullName, String registration, String position, String department, String schedule, String away) {}
    record Page(List<Row> items, long total) {}
    /** @param sameName a pessoa confirmou que é alguém diferente de quem já tem este nome */
    public record NewPerson(@NotNull UUID sourceId, @Size(max = 100) String externalId, @NotNull Map<EmployeeField, String> values, boolean sameName) {}
    /** @param effectiveOn desde quando vale a mudança; nulo = hoje; no futuro, fica marcada para o dia */
    public record Values(@NotNull UUID sourceId, @NotEmpty Map<EmployeeField, String> values, LocalDate effectiveOn, @Size(max = 200) String reason) {
        public Values(UUID sourceId, Map<EmployeeField, String> values, LocalDate effectiveOn) { this(sourceId, values, effectiveOn, null); }
    }
    /** @param kept campos em que o valor que vale continua sendo o de outra fonte; @param scheduled ficou marcada para uma data futura */
    public record Saved(List<String> kept, boolean scheduled) {}
    /** @param since desde quando vale */
    record Pay(String field, String label, String display, LocalDate since, String reason, String source, String actor) {}
    record Other(@NotNull UUID otherId) {}
    record Period(LocalDate hiredOn, LocalDate terminatedOn) {}
    record Placement(LocalDate startsOn, String department, String unit, String position, String costCenter) {}
    record Due(UUID id, String fullName, String department, EmployeeField field, String label, LocalDate date, boolean calculated) {}
    record Choice(@NotNull UUID sourceId) {}
    record External(@NotNull UUID sourceId, @NotBlank(message = "Informe o identificador.") @Size(max = 100) String externalId) {}
    record ExternalView(UUID sourceId, String sourceName, String externalId) {}
    record ClaimView(UUID sourceId, String sourceName, String value, String display, String method, OffsetDateTime receivedAt,
                     boolean selected, boolean decided, boolean stale, String transformation) {}
    /** @param calculated data sugerida pelas regras da empresa quando nenhuma fonte a informou */
    record FieldView(EmployeeField field, String label, EmployeeField.Type type, boolean sensitive, boolean conflict,
                     UUID officialSourceId, List<ClaimView> claims, String calculated) {}
    record Person(UUID id, String fullName, String status, List<FieldView> fields, List<ExternalView> externalIds,
                  List<Period> periods, List<Placement> placements, List<String> absentFrom, List<ScheduledChanges.View> scheduled, OffsetDateTime createdAt, OffsetDateTime updatedAt, OffsetDateTime anonymizedAt) {}
    record Change(long id, OffsetDateTime at, String label, String source, String kind, String display, boolean applied, String actor, String file, LocalDate effectiveOn, String reason) {}
    public record Created(UUID id) {}

    private final JdbcClient db;
    private final EmployeeHub hub;
    private final ScheduledChanges changes;
    private final Audit audit;

    PeopleController(JdbcClient db, EmployeeHub hub, ScheduledChanges changes, Audit audit) {
        this.changes = changes;
        this.db = db;
        this.hub = hub;
        this.audit = audit;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    public Page list(PeopleFilter filter, @RequestParam(defaultValue = "0") int page) {
        String where = filter.where();
        var params = filter.params();
        String cpf = filter.q() == null || !Actor.require().can(Permission.PEOPLE_SENSITIVE) ? "" : filter.q().replaceAll("[.\\-\\s]", "");
        if (cpf.matches("\\d{11}")) {
            where = " where e.cpf_index = decode(:cpf, 'hex')" + PeopleFilter.scope();
            params.put("cpf", hub.compareKey(EmployeeField.CPF, cpf));
        }
        // Quem tem exatamente o que foi digitado vem antes de quem só contém as palavras.
        boolean ranked = params.containsKey("exact");
        long total = db.sql("select count(*) from employee e" + where).params(params).query(Long.class).single();
        var items = db.sql("""
                select e.id, e.full_name, %s as status, e.hired_on, %s as missing, d.name as department, u.name as unit, p.name as position,
                       cardinality(e.open_conflicts) as conflicts, array_to_string(e.open_conflicts, ',') as differs, e.updated_at,
                       (select count(distinct c.source_id) from employee_claim c where c.employee_id = e.id) as sources
                from employee e left join department d on d.id = e.department_id left join unit u on u.id = e.unit_id
                left join job_position p on p.id = e.job_position_id""".formatted(PeopleFilter.SITUATION, PeopleFilter.missing()) + where
                + " order by " + (ranked ? """
                case when search_key(e.full_name) = search_key(:exact)
                          or exists (select 1 from employee_external_id x where x.employee_id = e.id and lower(x.external_id) = :exact) then 0
                     when strpos(' ' || search_key(e.full_name) || ' ', ' ' || search_key(:exact) || ' ') > 0 then 1 else 2 end, """ : "") + "lower(e.full_name), e.id limit " + PAGE_SIZE + " offset :offset")
                .params(params).param("offset", (long) Math.max(page, 0) * PAGE_SIZE).query(Row.class).list().stream()
                .map(r -> r.conflicts() == 0 ? r : new Row(r.id(), r.fullName(), r.status(), r.hiredOn(), r.department(), r.unit(), r.position(), r.conflicts(), r.sources(), r.updatedAt(), r.missing(),
                        String.join(", ", Arrays.stream(r.differs().split(",")).map(f -> EmployeeField.valueOf(f).label).toList()))).toList();
        return new Page(items, total);
    }

    /** As jornadas em uso, para filtrar por turno. */
    @GetMapping("/schedules")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    public List<String> schedules() {
        return db.sql("select min(c.value) from employee_claim c join employee e on e.id = c.employee_id where c.field = 'WORK_SCHEDULE' and c.selected and " + PeopleFilter.PRESENT + PeopleFilter.scope()
                + " group by lower(c.value) order by 1 limit 200").params(PeopleFilter.scopeParams()).query(String.class).list();
    }

    /** Quem é esperado em um dia, para a lista de presença. Férias e afastamentos aparecem sem o motivo. */
    @GetMapping("/attendance")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    public List<Expected> attendance(@RequestParam LocalDate day, @RequestParam(required = false) UUID department, @RequestParam(required = false) UUID unit, @RequestParam(required = false) String schedule) {
        var filter = new PeopleFilter(null, null, department, unit, null, null, null, null, false, false, false, null, null, null, null, null, null, schedule);
        return db.sql("""
                select e.id, e.full_name, d.name as department, p.name as position,
                       (select c.value from employee_claim c where c.employee_id = e.id and c.field = 'WORK_SCHEDULE' and c.selected) as schedule,
                       (select x.external_id from employee_external_id x join data_source s on s.id = x.source_id where x.employee_id = e.id
                        order by array_position(array['TIME', 'PAYROLL', 'HR'], s.category) nulls last, x.external_id limit 1) as registration,
                       case when exists (select 1 from vacation v where v.employee_id = e.id and :day between v.starts_on and v.starts_on + v.days - 1) then 'Férias'
                            when exists (select 1 from employee_leave l where l.employee_id = e.id and l.starts_on <= :day and coalesce(l.returned_on, 'infinity') > :day)
                              or e.status = 'ON_LEAVE' and not exists (select 1 from employee_leave l where l.employee_id = e.id) then 'Afastamento' end as away
                from employee e left join department d on d.id = e.department_id left join job_position p on p.id = e.job_position_id""" + filter.where()
                + " and employee_situation(e.status, e.hired_on, e.terminated_on, :day) in ('ACTIVE', 'ON_LEAVE') order by lower(e.full_name) limit 2000")
                .params(filter.params()).param("day", day).query(Expected.class).list();
    }

    @PostMapping
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(@Valid @RequestBody NewPerson body) {
        assertCanWrite(body.values());
        assertSource(body.sourceId());
        String name = body.values().get(EmployeeField.FULL_NAME);
        if (!body.sameName() && name != null) db.sql("select e.full_name from employee e where search_key(e.full_name) = :name" + PeopleFilter.scope() + " limit 1")
                .params(PeopleFilter.scopeParams()).param("name", EmployeeField.plain(name).replaceAll("\\s+", " ")).query(String.class).optional().ifPresent(found -> {
                    throw ApiException.conflict("Já existe um cadastro com o nome " + found + ". Se for outra pessoa, confirme para cadastrar mesmo assim.");
                });
        assertDates(body.values().get(EmployeeField.HIRED_ON), body.values().get(EmployeeField.TERMINATED_ON));
        UUID id = hub.create(EmployeeHub.Origin.manual(body.sourceId()), body.values());
        hub.received(body.sourceId());
        if (body.externalId() != null && !body.externalId().isBlank()) link(id, body.sourceId(), body.externalId());
        assertStillInScope(id);
        audit.record("PERSON_CREATED", "PERSON", id, Map.of("fields", body.values().keySet()));
        return new Created(id);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    public Person get(@PathVariable UUID id) {
        assertVisible(id);
        var official = hub.authorities();
        var names = references();
        var claims = new EnumMap<EmployeeField, List<ClaimView>>(EmployeeField.class);
        db.sql("select c.*, s.name as source_name, coalesce(s.freshness_days is not null"
                + " and c.received_at < now() - make_interval(days => s.freshness_days), false) as stale"
                + " from employee_claim c join data_source s on s.id = c.source_id where c.employee_id = :id"
                + " order by c.selected desc, lower(s.name)").param("id", id).query(rs -> {
            var field = EmployeeField.valueOf(rs.getString("field"));
            String value = field.sensitive ? null : rs.getString("value");
            claims.computeIfAbsent(field, f -> new java.util.ArrayList<>()).add(new ClaimView(rs.getObject("source_id", UUID.class),
                    rs.getString("source_name"), value, field.sensitive ? MASK : display(field, value, names), rs.getString("method"),
                    rs.getObject("received_at", OffsetDateTime.class), rs.getBoolean("selected"), rs.getBoolean("decided"), rs.getBoolean("stale"),
                    rs.getString("transformation")));
        });
        var periods = db.sql("select hired_on, terminated_on from employee_period where employee_id = :id order by hired_on desc").param("id", id).query(Period.class).list();
        var placements = db.sql("""
                select nullif(l.starts_on, '-infinity') as starts_on, d.name as department, u.name as unit, p.name as position, cc.name as cost_center
                from (select *, row(unit_id, department_id, job_position_id, cost_center_id) is not distinct from
                             lag(row(unit_id, department_id, job_position_id, cost_center_id)) over (order by starts_on) as same
                      from employee_placement where employee_id = :id) l left join department d on d.id = l.department_id left join unit u on u.id = l.unit_id
                left join job_position p on p.id = l.job_position_id left join cost_center cc on cc.id = l.cost_center_id
                where not l.same or l.starts_on = '-infinity' order by l.starts_on desc""").param("id", id).query(Placement.class).list();
        var absent = db.sql("select s.name from source_absence a join data_source s on s.id = a.source_id where a.employee_id = :id order by 1")
                .param("id", id).query(String.class).list();
        record Head(String fullName, String status, String[] openConflicts, OffsetDateTime createdAt, OffsetDateTime updatedAt, OffsetDateTime anonymizedAt) {}
        var head = db.sql("select e.*, " + PeopleFilter.SITUATION + " as situation from employee e where e.id = :id").param("id", id)
                .query((rs, i) -> new Head(rs.getString("full_name"), rs.getString("situation"),
                        (String[]) rs.getArray("open_conflicts").getArray(), rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("updated_at", OffsetDateTime.class), rs.getObject("anonymized_at", OffsetDateTime.class))).single();
        var conflicts = List.of(head.openConflicts());
        var calculated = new HashMap<String, String>();
        db.sql("select field, value::text from employee_calculated where employee_id = :id").param("id", id).query(rs -> { calculated.put(rs.getString(1), rs.getString(2)); });
        var fields = Arrays.stream(EmployeeField.values()).map(f -> new FieldView(f, f.label, f.type, f.sensitive,
                conflicts.contains(f.name()), official.get(f), claims.getOrDefault(f, List.of()), calculated.get(f.name()))).toList();
        var externalIds = db.sql("""
                select x.source_id, s.name as source_name, x.external_id from employee_external_id x
                join data_source s on s.id = x.source_id where x.employee_id = :id order by lower(s.name), x.external_id""")
                .param("id", id).query(ExternalView.class).list();
        return new Person(id, head.fullName(), head.status(), fields, externalIds, periods, placements, absent, changes.of(id, names, false), head.createdAt(), head.updatedAt(), head.anonymizedAt());
    }

    /** Valores sensíveis só saem daqui, e cada consulta fica registrada na auditoria. */
    @PostMapping("/{id}/sensitive")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW') and hasAuthority('PEOPLE_SENSITIVE')")
    public Map<EmployeeField, Map<UUID, String>> reveal(@PathVariable UUID id) {
        assertVisible(id);
        var result = new EnumMap<EmployeeField, Map<UUID, String>>(EmployeeField.class);
        for (var claim : db.sql("select field, source_id, value, compare_key, selected, decided from employee_claim where employee_id = :id")
                .param("id", id).query(EmployeeHub.Claim.class).list()) {
            if (claim.field().sensitive) result.computeIfAbsent(claim.field(), f -> new HashMap<>())
                    .put(claim.sourceId(), hub.open(id, claim.field(), claim.value()));
        }
        audit.record("SENSITIVE_VIEWED", "PERSON", id, Map.of("fields", result.keySet()));
        return result;
    }

    @GetMapping("/{id}/history")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    public List<Change> history(@PathVariable UUID id, @RequestParam(required = false) Long before) {
        assertVisible(id);
        var names = references();
        return db.sql("""
                select h.*, s.name as source_name, coalesce(m.display_name, u.email) as actor, i.file_name,
                       coalesce(h.effective_on, case when h.field = 'SALARY' then i.reference_month end) as since from employee_change h
                left join import_run i on i.id = h.import_id
                join data_source s on s.id = h.source_id left join app_user u on u.id = h.actor_id
                left join membership m on m.user_id = h.actor_id and m.tenant_id = h.tenant_id
                where h.employee_id = :id and (cast(:before as bigint) is null or h.id < cast(:before as bigint))
                order by h.id desc limit 50""").param("id", id).param("before", before)
                .query((rs, i) -> {
                    var field = EmployeeField.valueOf(rs.getString("field"));
                    String value = rs.getString("value");
                    return new Change(rs.getLong("id"), rs.getObject("at", OffsetDateTime.class), field.label, rs.getString("source_name"),
                            rs.getString("kind"), value == null ? null : field.sensitive ? MASK : display(field, value, names),
                            rs.getBoolean("applied"), rs.getString("actor"), rs.getString("file_name"), rs.getObject("since", LocalDate.class), rs.getString("reason"));
                }).list();
    }

    @PutMapping("/{id}/values")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    public Saved update(@PathVariable UUID id, @Valid @RequestBody Values body) {
        assertVisible(id);
        assertCanWrite(body.values());
        assertSource(body.sourceId());
        if (body.values().get(EmployeeField.TERMINATED_ON) != null) assertDates(body.values().containsKey(EmployeeField.HIRED_ON) ? body.values().get(EmployeeField.HIRED_ON)
                : db.sql("select hired_on::text from employee where id = :id").param("id", id).query(String.class).optional().orElse(null), body.values().get(EmployeeField.TERMINATED_ON));
        String reason = body.reason() == null || body.reason().isBlank() ? null : body.reason().strip();
        if (body.effectiveOn() != null) {
            if (body.effectiveOn().isAfter(LocalDate.now(ZoneId.of("America/Sao_Paulo")))) {
                changes.add(id, body.sourceId(), body.values(), body.effectiveOn(), reason, null);
                audit.record("CHANGE_SCHEDULED", "PERSON", id, Map.of("fields", body.values().keySet(), "day", body.effectiveOn().toString()));
                return new Saved(List.of(), true);
            }
            hub.effectiveOn(body.effectiveOn());
        }
        if (reason != null) hub.because(reason);
        hub.record(id, EmployeeHub.Origin.manual(body.sourceId()), body.values());
        hub.received(body.sourceId());
        assertStillInScope(id);
        audit.record("PERSON_CHANGED", "PERSON", id, Map.of("fields", body.values().keySet()));
        return new Saved(db.sql("""
                select c.field from employee_claim c where c.employee_id = :id and c.source_id = :source and c.field = any(:fields) and not c.selected
                and exists (select 1 from employee_claim o where o.employee_id = c.employee_id and o.field = c.field and o.selected and o.compare_key <> c.compare_key)""")
                .param("id", id).param("source", body.sourceId()).param("fields", body.values().keySet().stream().map(Enum::name).toArray(String[]::new))
                .query(String.class).list().stream().map(f -> EmployeeField.valueOf(f).label).toList(), false);
    }

    /** Retira uma mudança marcada, ou o aviso de uma que não pôde ser aplicada. */
    @DeleteMapping("/{id}/scheduled/{change}")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelScheduled(@PathVariable UUID id, @PathVariable UUID change) {
        assertVisible(id);
        changes.cancel(id, change);
        audit.record("CHANGE_UNSCHEDULED", "PERSON", id, Map.of());
    }

    /** Salário e benefícios ao longo do tempo, com os valores abertos. A consulta fica na auditoria. */
    @PostMapping("/{id}/compensation/sensitive")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW') and hasAuthority('PEOPLE_SENSITIVE')")
    public List<Pay> compensation(@PathVariable UUID id) {
        assertVisible(id);
        var result = db.sql("""
                select h.field, h.value, h.reason, s.name as source, coalesce(m.display_name, 'Sistema') as actor,
                       coalesce(h.effective_on, i.reference_month, (h.at at time zone 'America/Sao_Paulo')::date) as since
                from employee_change h join data_source s on s.id = h.source_id left join import_run i on i.id = h.import_id left join membership m on m.user_id = h.actor_id
                where h.employee_id = :id and h.applied and h.field = any(:fields) order by since desc, h.id desc limit 500""")
                .param("id", id).param("fields", Arrays.stream(EmployeeField.values()).filter(EmployeeField::compensation).map(Enum::name).toArray(String[]::new))
                .query((rs, i) -> {
                    var field = EmployeeField.valueOf(rs.getString("field"));
                    return new Pay(field.name(), field.label, rs.getString("value") == null ? null : hub.open(id, field, rs.getString("value")), rs.getObject("since", LocalDate.class),
                            rs.getString("reason"), rs.getString("source"), rs.getString("actor"));
                }).list();
        audit.record("SENSITIVE_VIEWED", "PERSON", id, Map.of("fields", List.of("COMPENSATION")));
        return result;
    }

    /** Junta a este o cadastro repetido da mesma pessoa. */
    @PostMapping("/{id}/merge")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT') and hasAuthority('PEOPLE_RESOLVE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void merge(@PathVariable UUID id, @Valid @RequestBody Other body) {
        assertVisible(id);
        assertVisible(body.otherId());
        if (id.equals(body.otherId())) throw ApiException.invalid("Escolha dois cadastros diferentes.");
        hub.merge(id, body.otherId());
        assertStillInScope(id);
        audit.record("PERSON_MERGED", "PERSON", id, Map.of());
    }

    /** Datas com prazo de quem está no quadro: as que já passaram e as dos próximos dias. */
    @GetMapping("/due")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    public List<Due> due(@RequestParam(defaultValue = "60") int days, @RequestParam(required = false) UUID department, @RequestParam(required = false) UUID unit) {
        var filter = PeopleFilter.of("PRESENT", department, unit);
        return db.sql("select e.id, e.full_name, d.name as department, c.field, c.value as date, c.calculated from employee e left join department d on d.id = e.department_id"
                + " join (select employee_id, field, value::date as value, false as calculated from employee_claim where selected and field = any(:deadlines)"
                + " union all select employee_id, field, value, true from employee_calculated) c on c.employee_id = e.id" + filter.where()
                + " and c.value <= brazil_today() + :days and (c.field in ('VACATION_LIMIT', 'MEDICAL_EXAM_DUE') or c.field = 'LEAVE_ENDS_ON' and e.status = 'ON_LEAVE'"
                + " or c.value >= brazil_today()) order by c.value, lower(e.full_name) limit 1000")
                .params(filter.params()).param("days", Math.clamp(days, 0, 400))
                .param("deadlines", Arrays.stream(EmployeeField.values()).filter(EmployeeField::deadline).map(Enum::name).toArray(String[]::new))
                .query((rs, i) -> {
                    var field = EmployeeField.valueOf(rs.getString("field"));
                    return new Due(rs.getObject("id", UUID.class), rs.getString("full_name"), rs.getString("department"), field, field.label, rs.getObject("date", LocalDate.class), rs.getBoolean("calculated"));
                }).list();
    }

    @PostMapping("/{id}/fields/{field}/resolve")
    @PreAuthorize("hasAuthority('PEOPLE_RESOLVE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resolve(@PathVariable UUID id, @PathVariable EmployeeField field, @Valid @RequestBody Choice body) {
        assertVisible(id);
        assertCanWrite(Map.of(field, ""));
        hub.decide(id, field, body.sourceId());
        assertStillInScope(id);
        audit.record("CONFLICT_RESOLVED", "PERSON", id, Map.of("field", field.label));
    }

    @PostMapping("/{id}/external-ids")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void addExternalId(@PathVariable UUID id, @Valid @RequestBody External body) {
        assertVisible(id);
        assertSource(body.sourceId());
        link(id, body.sourceId(), body.externalId());
        audit.record("EXTERNAL_ID_LINKED", "PERSON", id, Map.of("externalId", body.externalId().trim()));
    }

    @PostMapping("/{id}/external-ids/remove")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeExternalId(@PathVariable UUID id, @Valid @RequestBody External body) {
        assertVisible(id);
        if (db.sql("delete from employee_external_id where employee_id = :id and source_id = :source and external_id = :external")
                .param("id", id).param("source", body.sourceId()).param("external", body.externalId()).update() == 0)
            throw ApiException.notFound();
        audit.record("EXTERNAL_ID_UNLINKED", "PERSON", id, Map.of("externalId", body.externalId()));
    }

    /** Admissão depois do desligamento só acontece em readmissão, quando se informa a nova admissão de quem já tinha saído. */
    private static void assertDates(String hired, String terminated) {
        hired = EmployeeField.HIRED_ON.normalize(hired);
        terminated = EmployeeField.TERMINATED_ON.normalize(terminated);
        if (hired != null && terminated != null && terminated.compareTo(hired) < 0) throw ApiException.invalid("O desligamento não pode ser anterior à admissão.");
    }

    private void link(UUID id, UUID sourceId, String externalId) {
        if (!hub.link(id, sourceId, externalId.trim())) throw ApiException.conflict("Este identificador já está ligado a um colaborador nesta fonte.");
    }

    private void assertVisible(UUID id) {
        if (db.sql("select 1 from employee e where e.id = :id" + PeopleFilter.scope()).params(PeopleFilter.scopeParams()).param("id", id)
                .query(Integer.class).optional().isEmpty()) throw ApiException.notFound();
    }

    private void assertStillInScope(UUID id) {
        if (db.sql("select 1 from employee e where e.id = :id" + PeopleFilter.scope()).params(PeopleFilter.scopeParams()).param("id", id)
                .query(Integer.class).optional().isEmpty())
            throw ApiException.forbidden("O seu acesso é restrito; o colaborador precisa ficar em um dos seus departamentos e unidades.");
    }

    private static void assertCanWrite(Map<EmployeeField, String> values) {
        if (values.keySet().stream().anyMatch(f -> f.sensitive) && !Actor.require().can(Permission.PEOPLE_SENSITIVE))
            throw ApiException.forbidden("Você não tem permissão para informar dados sensíveis.");
    }

    private void assertSource(UUID id) {
        if (!db.sql("select active from data_source where id = :id").param("id", id).query(Boolean.class).optional().orElse(false))
            throw ApiException.invalid("Escolha uma fonte de dados ativa.");
    }

    private Map<String, String> references() {
        var names = new HashMap<String, String>();
        db.sql("""
                select id, name from unit union all select id, name from department
                union all select id, name from job_position union all select id, name from cost_center""")
                .query(rs -> { names.put(rs.getString("id"), rs.getString("name")); });
        return names;
    }

    private static String display(EmployeeField field, String value, Map<String, String> names) {
        return field.type == EmployeeField.Type.REFERENCE ? names.getOrDefault(value, "—") : value;
    }
}
