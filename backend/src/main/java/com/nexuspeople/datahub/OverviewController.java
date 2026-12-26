package com.nexuspeople.datahub;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@Transactional(readOnly = true)
public class OverviewController {
    /** Cada número corresponde a um filtro da lista de pessoas, para que sempre seja possível abrir os registros. */
    record People(long active, long onLeave, long terminated, long conflicts, long incomplete) {}

    private final JdbcClient db;

    OverviewController(JdbcClient db) { this.db = db; }

    @GetMapping("/api/overview")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    public People people(@RequestParam(required = false) UUID department, @RequestParam(required = false) UUID unit) {
        var filter = PeopleFilter.of(department, unit);
        return db.sql("select count(*) filter (where e.status = 'ACTIVE') as active, count(*) filter (where e.status = 'ON_LEAVE') as on_leave,"
                + " count(*) filter (where e.status = 'TERMINATED') as terminated, count(*) filter (where e.open_conflicts <> '{}') as conflicts,"
                + " count(*) filter (where " + PeopleFilter.INCOMPLETE + ") as incomplete from employee e" + filter.where())
                .params(filter.params()).query(People.class).single();
    }
}
