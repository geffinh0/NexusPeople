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

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@RestController
@Transactional(readOnly = true)
public class AuditController {
    record Entry(long id, OffsetDateTime at, String actorName, String action, String entityType, UUID entityId, JsonNode detail, String ip) {}

    private final JdbcClient db;
    private final ObjectMapper json;

    AuditController(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    @GetMapping("/api/audit")
    @PreAuthorize("hasAuthority('AUDIT_VIEW')")
    public List<Entry> company(@RequestParam(required = false) Long before, @RequestParam(required = false) String action) {
        return find(Actor.require().tenantId(), before, action);
    }

    @GetMapping("/api/platform/audit")
    @PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
    public List<Entry> platform(@RequestParam(required = false) Long before, @RequestParam(required = false) String action) {
        return find(null, before, action);
    }

    private List<Entry> find(UUID tenant, Long before, String action) {
        return db.sql("""
                select * from audit_log
                where tenant_id is not distinct from cast(:tenant as uuid)
                  and (cast(:before as bigint) is null or id < cast(:before as bigint))
                  and (cast(:action as text) is null or action = :action)
                order by id desc limit 50""")
                .param("tenant", tenant == null ? null : tenant.toString()).param("before", before)
                .param("action", action == null || action.isBlank() ? null : action)
                .query((rs, i) -> new Entry(rs.getLong("id"), rs.getObject("at", OffsetDateTime.class), rs.getString("actor_name"),
                        rs.getString("action"), rs.getString("entity_type"), rs.getObject("entity_id", UUID.class),
                        json.readTree(rs.getString("detail")), rs.getString("ip")))
                .list();
    }
}
