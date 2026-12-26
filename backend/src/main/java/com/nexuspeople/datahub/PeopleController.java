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
    static final String INCOMPLETE = "(e.department_id is null or e.unit_id is null or e.job_position_id is null or e.hired_on is null or e.cpf_index is null)";

    record Row(UUID id, String fullName, String status, LocalDate hiredOn, String department, String unit, String position,
               int conflicts, int sources, OffsetDateTime updatedAt) {}
    record Page(List<Row> items, long total) {}
    record NewPerson(@NotNull UUID sourceId, @Size(max = 100) String externalId, @NotNull Map<EmployeeField, String> values) {}
    record Values(@NotNull UUID sourceId, @NotEmpty Map<EmployeeField, String> values) {}
    record Choice(@NotNull UUID sourceId) {}
    record External(@NotNull UUID sourceId, @NotBlank(message = "Informe o identificador.") @Size(max = 100) String externalId) {}
    record ExternalView(UUID sourceId, String sourceName, String externalId) {}
    record ClaimView(UUID sourceId, String sourceName, String value, String display, String method, OffsetDateTime receivedAt,
                     boolean selected, boolean decided, boolean stale, String transformation) {}
    record FieldView(EmployeeField field, String label, EmployeeField.Type type, boolean sensitive, boolean conflict,
                     UUID officialSourceId, List<ClaimView> claims) {}
    record Person(UUID id, String fullName, String status, List<FieldView> fields, List<ExternalView> externalIds,
                  OffsetDateTime createdAt, OffsetDateTime updatedAt) {}
    record Change(long id, OffsetDateTime at, String label, String source, String kind, String display, boolean applied, String actor, String file) {}
    record Created(UUID id) {}

    private final JdbcClient db;
    private final EmployeeHub hub;
    private final Audit audit;

    PeopleController(JdbcClient db, EmployeeHub hub, Audit audit) {
        this.db = db;
        this.hub = hub;
        this.audit = audit;
    }

    /** Restrição por atributo do usuário. Vai em toda consulta a employee (alias e). */
    static String scopeFilter() {
        var me = Actor.require();
        return (me.departmentIds().isEmpty() ? "" : " and e.department_id = any(:myDepartments)")
                + (me.unitIds().isEmpty() ? "" : " and e.unit_id = any(:myUnits)");
    }

    static Map<String, Object> scopeParams() {
        var me = Actor.require();
        var params = new HashMap<String, Object>();
        if (!me.departmentIds().isEmpty()) params.put("myDepartments", me.departmentIds().toArray(UUID[]::new));
        if (!me.unitIds().isEmpty()) params.put("myUnits", me.unitIds().toArray(UUID[]::new));
        return params;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    public Page list(@RequestParam(defaultValue = "") String q, @RequestParam(required = false) String status,
                     @RequestParam(required = false) UUID department, @RequestParam(required = false) UUID unit,
                     @RequestParam(required = false) UUID source,
                     @RequestParam(name = "import", required = false) UUID importId, @RequestParam(defaultValue = "false") boolean conflicts,
                     @RequestParam(defaultValue = "false") boolean incomplete, @RequestParam(defaultValue = "0") int page) {
        var where = new StringBuilder(" where true").append(scopeFilter());
        var params = scopeParams();
        if (!q.isBlank()) {
            where.append(" and (lower(e.full_name) like :q escape '!' or exists (select 1 from employee_external_id x"
                    + " where x.employee_id = e.id and lower(x.external_id) = :exact))");
            String exact = q.trim().toLowerCase();
            params.put("exact", exact);
            params.put("q", "%" + exact.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        if (status != null && !status.isBlank()) { where.append(" and e.status = :status"); params.put("status", status); }
        if (department != null) { where.append(" and e.department_id = :department"); params.put("department", department); }
        if (unit != null) { where.append(" and e.unit_id = :unit"); params.put("unit", unit); }
        if (source != null) {
            where.append(" and exists (select 1 from employee_claim c where c.employee_id = e.id and c.source_id = :source)");
            params.put("source", source);
        }
        if (importId != null) {
            where.append(" and exists (select 1 from employee_claim c where c.employee_id = e.id and c.import_id = :import)");
            params.put("import", importId);
        }
        if (conflicts) where.append(" and e.open_conflicts <> '{}'");
        if (incomplete) where.append(" and ").append(INCOMPLETE);

        long total = db.sql("select count(*) from employee e" + where).params(params).query(Long.class).single();
        var items = db.sql("""
                select e.id, e.full_name, e.status, e.hired_on, d.name as department, u.name as unit, p.name as position,
                       cardinality(e.open_conflicts) as conflicts, e.updated_at,
                       (select count(distinct c.source_id) from employee_claim c where c.employee_id = e.id) as sources
                from employee e left join department d on d.id = e.department_id left join unit u on u.id = e.unit_id
                left join job_position p on p.id = e.job_position_id""" + where
                + " order by lower(e.full_name), e.id limit " + PAGE_SIZE + " offset :offset")
                .params(params).param("offset", (long) Math.max(page, 0) * PAGE_SIZE).query(Row.class).list();
        return new Page(items, total);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(@Valid @RequestBody NewPerson body) {
        assertCanWrite(body.values());
        assertSource(body.sourceId());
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
        record Head(String fullName, String status, String[] openConflicts, OffsetDateTime createdAt, OffsetDateTime updatedAt) {}
        var head = db.sql("select * from employee where id = :id").param("id", id)
                .query((rs, i) -> new Head(rs.getString("full_name"), rs.getString("status"),
                        (String[]) rs.getArray("open_conflicts").getArray(), rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("updated_at", OffsetDateTime.class))).single();
        var conflicts = List.of(head.openConflicts());
        var fields = Arrays.stream(EmployeeField.values()).map(f -> new FieldView(f, f.label, f.type, f.sensitive,
                conflicts.contains(f.name()), official.get(f), claims.getOrDefault(f, List.of()))).toList();
        var externalIds = db.sql("""
                select x.source_id, s.name as source_name, x.external_id from employee_external_id x
                join data_source s on s.id = x.source_id where x.employee_id = :id order by lower(s.name), x.external_id""")
                .param("id", id).query(ExternalView.class).list();
        return new Person(id, head.fullName(), head.status(), fields, externalIds, head.createdAt(), head.updatedAt());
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
                select h.*, s.name as source_name, coalesce(m.display_name, u.email) as actor, i.file_name from employee_change h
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
                            rs.getBoolean("applied"), rs.getString("actor"), rs.getString("file_name"));
                }).list();
    }

    @PutMapping("/{id}/values")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable UUID id, @Valid @RequestBody Values body) {
        assertVisible(id);
        assertCanWrite(body.values());
        assertSource(body.sourceId());
        hub.record(id, EmployeeHub.Origin.manual(body.sourceId()), body.values());
        hub.received(body.sourceId());
        assertStillInScope(id);
        audit.record("PERSON_CHANGED", "PERSON", id, Map.of("fields", body.values().keySet()));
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

    private void link(UUID id, UUID sourceId, String externalId) {
        if (!hub.link(id, sourceId, externalId.trim())) throw ApiException.conflict("Este identificador já está ligado a um colaborador nesta fonte.");
    }

    private void assertVisible(UUID id) {
        if (db.sql("select 1 from employee e where e.id = :id" + scopeFilter()).params(scopeParams()).param("id", id)
                .query(Integer.class).optional().isEmpty()) throw ApiException.notFound();
    }

    private void assertStillInScope(UUID id) {
        if (db.sql("select 1 from employee e where e.id = :id" + scopeFilter()).params(scopeParams()).param("id", id)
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
