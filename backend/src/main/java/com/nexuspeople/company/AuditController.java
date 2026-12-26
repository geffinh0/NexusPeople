package com.nexuspeople.company;

import com.nexuspeople.access.Actor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.nexuspeople.datahub.EmployeeField;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.shared.Audit;
import com.nexuspeople.shared.Csv;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import java.util.List;
import java.util.UUID;

@RestController
@Transactional(readOnly = true)
public class AuditController {
    record Entry(long id, OffsetDateTime at, String actorName, String action, String entityType, UUID entityId, JsonNode detail, String ip) {}

    private final JdbcClient db;
    private final ObjectMapper json;
    private final Audit audit;

    AuditController(JdbcClient db, ObjectMapper json, Audit audit) {
        this.audit = audit;
        this.db = db;
        this.json = json;
    }

    /** @param from e to: dias, inclusive; actor: parte do nome de quem fez; entity: o registro afetado */
    record Search(Long before, String action, LocalDate from, LocalDate to, String actor, UUID entity) {}

    @GetMapping("/api/audit")
    @PreAuthorize("hasAuthority('AUDIT_VIEW')")
    @Transactional(readOnly = true)
    public List<Entry> company(Search search) { return find(Actor.require().tenantId(), search, 50); }

    @GetMapping("/api/platform/audit")
    @PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
    @Transactional(readOnly = true)
    public List<Entry> platform(Search search) { return find(null, search, 50); }

    @GetMapping("/api/audit/export")
    @PreAuthorize("hasAuthority('AUDIT_VIEW')")
    @Transactional
    public ResponseEntity<byte[]> export(Search search) {
        var entries = find(Actor.require().tenantId(), search, 20_000);
        var out = new StringBuilder("\uFEFFQuando;Quem;Ação;Registro;Detalhes;Endereço\r\n");
        var time = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss").withZone(ZoneId.of("America/Sao_Paulo"));
        for (var e : entries) out.append(Csv.line(Arrays.asList(time.format(e.at()), e.actorName(), e.action(), e.entityId(), e.detail(), e.ip())));
        audit.record("AUDIT_EXPORTED", null, null, Map.of("rows", entries.size()));
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=auditoria-" + LocalDate.now() + ".csv")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).body(out.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Quem tem acesso restrito vê o que fez e o que foi feito com os colaboradores que pode ver. */
    private List<Entry> find(UUID tenant, Search q, int limit) {
        var me = Actor.require();
        boolean restricted = tenant != null && (!me.departmentIds().isEmpty() || !me.unitIds().isEmpty());
        var params = restricted ? PeopleFilter.scopeParams() : new HashMap<String, Object>();
        params.put("tenant", tenant == null ? null : tenant.toString());
        params.put("before", q.before());
        params.put("action", q.action() == null || q.action().isBlank() ? null : q.action());
        params.put("from", q.from() == null ? null : q.from().toString());
        params.put("to", q.to() == null ? null : q.to().toString());
        params.put("actor", q.actor() == null || q.actor().isBlank() ? null : "%" + EmployeeField.plain(q.actor()).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        params.put("entity", q.entity() == null ? null : q.entity().toString());
        params.put("limit", limit);
        return db.sql("""
                select * from audit_log l
                where tenant_id is not distinct from cast(:tenant as uuid)
                  and (cast(:before as bigint) is null or id < cast(:before as bigint))
                  and (cast(:action as text) is null or action = :action)
                  and (cast(:from as date) is null or at >= cast(:from as date)::timestamp at time zone 'America/Sao_Paulo')
                  and (cast(:to as date) is null or at < (cast(:to as date) + 1)::timestamp at time zone 'America/Sao_Paulo')
                  and (cast(:actor as text) is null or search_key(actor_name) like :actor escape '!')
                  and (cast(:entity as uuid) is null or entity_id = cast(:entity as uuid))"""
                + (restricted ? " and (l.actor_id = ctx_user() or l.entity_type = 'PERSON' and exists (select 1 from employee e where e.id = l.entity_id" + PeopleFilter.scope() + "))" : "")
                + " order by id desc limit :limit").params(params)
                .query((rs, i) -> new Entry(rs.getLong("id"), rs.getObject("at", OffsetDateTime.class), rs.getString("actor_name"),
                        rs.getString("action"), rs.getString("entity_type"), rs.getObject("entity_id", UUID.class),
                        json.readTree(rs.getString("detail")), rs.getString("ip")))
                .list();
    }
}
