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
    record People(long active, long onLeave, long terminated, long upcoming, long conflicts, long incomplete) {}

    private final JdbcClient db;

    OverviewController(JdbcClient db) { this.db = db; }

    @GetMapping("/api/overview")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    public People people(@RequestParam(required = false) UUID department, @RequestParam(required = false) UUID unit) {
        var filter = PeopleFilter.of(department, unit);
        return db.sql("select count(*) filter (where s = 'ACTIVE') as active, count(*) filter (where s = 'ON_LEAVE') as on_leave,"
                + " count(*) filter (where s = 'TERMINATED') as terminated, count(*) filter (where s = 'UPCOMING') as upcoming,"
                + " count(*) filter (where open_conflicts <> '{}') as conflicts, count(*) filter (where incomplete) as incomplete"
                + " from (select " + PeopleFilter.SITUATION + " as s, e.open_conflicts, " + PeopleFilter.incompleteSql() + " as incomplete from employee e" + filter.where() + ") x")
                .params(filter.params()).query(People.class).single();
    }
}
