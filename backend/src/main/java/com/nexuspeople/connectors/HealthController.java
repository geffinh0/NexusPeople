package com.nexuspeople.connectors;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Todas as integrações em uma tela só: o que chegou, o que falhou e o que vem a seguir. */
@RestController
public class HealthController {
    enum State { FAILING, STOPPED, STALE, REVIEW, NEVER, OK, PAUSED }

    private record Row(UUID id, String name, String method, boolean active, OffsetDateTime lastReceivedAt, Integer freshnessDays, boolean stale, boolean connected, Integer everyHours,
                       OffsetDateTime nextRunAt, String runStatus, OffsetDateTime runAt, String runError, UUID importId, String importFile, OffsetDateTime importAt, int importLeft) {}
    /** @param error o que a última busca respondeu; só para quem cuida das conexões */
    record Health(UUID id, String name, String method, State state, OffsetDateTime lastReceivedAt, Integer freshnessDays, Integer everyHours, OffsetDateTime nextRunAt,
                  OffsetDateTime runAt, String error, UUID importId, String importFile, OffsetDateTime importAt, int importLeft) {}

    private final JdbcClient db;

    HealthController(JdbcClient db) { this.db = db; }

    @GetMapping("/api/integrations/health")
    @PreAuthorize("hasAuthority('SOURCES_VIEW')")
    @Transactional(readOnly = true)
    public List<Health> health() {
        boolean manages = Actor.require().can(Permission.SOURCES_MANAGE);
        return db.sql("""
                select s.id, s.name, s.method, s.active, s.last_received_at, s.freshness_days,
                       coalesce(s.last_received_at < now() - make_interval(days => s.freshness_days), false) as stale,
                       c.id is not null as connected, c.every_hours, c.next_run_at, r.status as run_status, r.started_at as run_at, r.error as run_error,
                       i.id as import_id, i.file_name as import_file, i.finished_at as import_at, coalesce(i.failed + i.pending, 0) as import_left
                from data_source s left join connector c on c.source_id = s.id
                left join lateral (select * from connector_run r where r.connector_id = c.id and r.status <> 'RUNNING' order by r.started_at desc limit 1) r on true
                left join lateral (select * from import_run i where i.source_id = s.id and i.status = 'DONE' order by i.finished_at desc limit 1) i on true
                where not s.builtin""").query(Row.class).list().stream()
                .map(r -> new Health(r.id(), r.name(), r.method(), state(r), r.lastReceivedAt(), r.freshnessDays(), r.everyHours(), r.nextRunAt(), r.runAt(),
                        manages && "FAILED".equals(r.runStatus()) ? r.runError() : null, r.importId(), r.importFile(), r.importAt(), r.importLeft()))
                .sorted(java.util.Comparator.comparing(Health::state).thenComparing(h -> h.name().toLowerCase())).toList();
    }

    private static State state(Row r) {
        if (!r.active()) return State.PAUSED;
        if (r.connected() && r.everyHours() != null && r.nextRunAt() == null) return State.STOPPED;
        if ("FAILED".equals(r.runStatus())) return State.FAILING;
        if (r.stale()) return State.STALE;
        if (r.lastReceivedAt() == null) return State.NEVER;
        return r.importLeft() > 0 ? State.REVIEW : State.OK;
    }
}
