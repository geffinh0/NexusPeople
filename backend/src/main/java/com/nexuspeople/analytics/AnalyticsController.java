package com.nexuspeople.analytics;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.nexuspeople.datahub.EmployeeField;
import com.nexuspeople.datahub.EmployeeHub;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.shared.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Indicadores do quadro, calculados pelas datas de admissão e desligamento. Rotatividade = média entre admissões e
 * desligamentos do período, dividida pela média entre o quadro no início e no fim dele.
 */
@RestController
@RequestMapping("/api/analytics")
@Transactional(readOnly = true)
public class AnalyticsController {
    private static final ZoneId BRAZIL = ZoneId.of("America/Sao_Paulo");
    private static final String MOVEMENT = """
            count(distinct e.employee_id) filter (where e.hired_on < p.first and (e.terminated_on is null or e.terminated_on >= p.first) and e.starts_on < p.first and e.until >= p.first) as opening,
            count(distinct e.employee_id) filter (where e.hired_on <= p.last and (e.terminated_on is null or e.terminated_on > p.last) and e.starts_on <= p.last and e.until > p.last) as closing,
            count(distinct e.employee_id) filter (where e.hired_on between p.first and p.last and e.starts_on <= e.hired_on and e.until > e.hired_on) as hires,
            count(distinct e.employee_id) filter (where e.terminated_on between p.first and p.last and e.starts_on <= e.terminated_on and e.until > e.terminated_on) as terminations
            """;

    enum Dimension {
        UNIT("unit_id", "unit"), DEPARTMENT("department_id", "department"), POSITION("job_position_id", "job_position");

        final String column, table;
        Dimension(String column, String table) { this.column = column; this.table = table; }
    }

    record Movement(LocalDate first, LocalDate last, long opening, long closing, long hires, long terminations) {
        @JsonProperty public Double turnover() { return opening + closing == 0 ? null : 100.0 * (hires + terminations) / (opening + closing); }
        /** Desligamentos sobre o quadro médio. */
        @JsonProperty public Double terminationRate() { return opening + closing == 0 ? null : 200.0 * terminations / (opening + closing); }
    }
    record Group(UUID id, String name, long opening, long closing, long hires, long terminations) {
        @JsonProperty public Double turnover() { return opening + closing == 0 ? null : 100.0 * (hires + terminations) / (opening + closing); }
        /** Desligamentos sobre o quadro médio. */
        @JsonProperty public Double terminationRate() { return opening + closing == 0 ? null : 200.0 * terminations / (opening + closing); }
    }
    /** @param undated pessoas que ficam fora da conta por falta de data de admissão ou de desligamento */
    record Analytics(Movement total, List<Movement> months, Map<Dimension, List<Group>> groups, long undated) {}
    record Cost(UUID id, String name, long people, BigDecimal total) {}
    /** Por que o total não aparece: grupo pequeno, somado a outros na lista por departamento, ou recorte por unidade. */
    enum Hidden { SMALL, UNIT }
    /** @param total nulo quando revelaria o salário de alguém, sozinho ou pela diferença com outro número já mostrado */
    record Payroll(BigDecimal total, long people, long withoutSalary, List<Cost> departments, Hidden hidden) {}
    static final int MINIMUM_GROUP = 3;

    private final JdbcClient db;
    private final EmployeeHub hub;

    AnalyticsController(JdbcClient db, EmployeeHub hub) {
        this.db = db;
        this.hub = hub;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    public Analytics analytics(@RequestParam YearMonth from, @RequestParam YearMonth to, @RequestParam(required = false) UUID department,
                               @RequestParam(required = false) UUID unit) {
        var today = LocalDate.now(BRAZIL);
        if (to.isAfter(YearMonth.from(today))) to = YearMonth.from(today);
        if (from.isAfter(to)) throw ApiException.invalid("O início do período precisa vir antes do fim.");
        if (from.plusMonths(60).isBefore(to)) throw ApiException.invalid("Escolha um período de até 5 anos.");
        var filter = PeopleFilter.of(department, unit);
        // Cada pessoa conta no departamento em que estava na época.
        String people = "(select s.* from employee_slice s where s.employee_id in (select e.id from employee e" + PeopleFilter.of(null, null).where() + ")" + filter.place("s") + ") e";
        var params = filter.params();
        params.put("first", from.atDay(1));
        params.put("last", to.atEndOfMonth().isAfter(today) ? today : to.atEndOfMonth());

        var months = db.sql("""
                with p as (select m::date as first, least((m + interval '1 month - 1 day')::date, cast(:last as date)) as last
                           from generate_series(cast(:first as timestamp), cast(:last as timestamp), interval '1 month') m)
                select p.first, p.last,""" + " " + MOVEMENT + " from p left join " + people + " on true group by p.first, p.last order by p.first")
                .params(params).query(Movement.class).list();
        String period = "(select cast(:first as date) as first, cast(:last as date) as last) p";
        var total = db.sql("select p.first, p.last, " + MOVEMENT + " from " + period + " left join " + people + " on true group by p.first, p.last")
                .params(params).query(Movement.class).single();
        var groups = new LinkedHashMap<Dimension, List<Group>>();
        for (var d : Dimension.values()) groups.put(d, db.sql("select * from (select g.id, g.name, " + MOVEMENT + " from " + people + " cross join " + period
                + " left join " + d.table + " g on g.id = e." + d.column + " group by g.id, g.name) x where opening + closing + hires + terminations > 0 order by closing desc, name")
                .params(params).query(Group.class).list());
        long undated = db.sql("select count(*) from employee e" + filter.where() + " and " + PeopleFilter.UNDATED).params(params).query(Long.class).single();
        return new Analytics(total, months, groups, undated);
    }

    /**
     * Soma dos salários de quem está no quadro hoje. Só totais saem daqui, e sempre os mesmos: o da empresa e o de cada
     * departamento da lista protegida. Combinar filtros permitiria chegar, por subtração, ao salário de uma pessoa, sem registro
     * da consulta; por isso o recorte por unidade não existe e o de um departamento só repete o que a lista já mostra.
     */
    @GetMapping("/payroll")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW') and hasAuthority('PAYROLL_TOTALS')")
    public Payroll payroll(@RequestParam(required = false) UUID department, @RequestParam(required = false) UUID unit) {
        if (unit != null) return new Payroll(null, 0, 0, List.of(), Hidden.UNIT);
        var filter = PeopleFilter.of(null, null);
        var salaries = new ArrayList<Salary>();
        db.sql("select e.id, e.department_id, d.name, c.value from employee e left join department d on d.id = e.department_id"
                + " left join employee_claim c on c.employee_id = e.id and c.field = 'SALARY' and c.selected" + filter.where()
                + " and " + PeopleFilter.PRESENT).params(filter.params()).query(rs -> {
            salaries.add(new Salary(rs.getObject("department_id", UUID.class), rs.getString("name"),
                    rs.getString("value") == null ? null : new BigDecimal(hub.open(rs.getObject("id", UUID.class), EmployeeField.SALARY, rs.getString("value")))));
        });
        var all = sum(salaries);
        if (department == null) return all;
        long missing = salaries.stream().filter(s -> department.equals(s.department()) && s.value() == null).count();
        return all.departments().stream().filter(c -> department.equals(c.id())).findFirst().map(c -> new Payroll(c.total(), c.people(), missing, List.of(c), null))
                .orElseGet(() -> new Payroll(null, salaries.stream().filter(s -> department.equals(s.department()) && s.value() != null).count(), missing, List.of(), Hidden.SMALL));
    }

    /** @param value nulo quando nenhuma fonte informou */
    record Salary(UUID department, String name, BigDecimal value) {}

    static Payroll sum(Collection<Salary> salaries) {
        var totals = new LinkedHashMap<UUID, Cost>();
        for (var s : salaries) if (s.value() != null)
            totals.merge(s.department(), new Cost(s.department(), s.name(), 1, s.value()), (a, b) -> new Cost(a.id(), a.name(), a.people() + 1, a.total().add(b.total())));
        long people = totals.values().stream().mapToLong(Cost::people).sum(), missing = salaries.size() - people;
        if (people < MINIMUM_GROUP) return new Payroll(null, people, missing, List.of(), Hidden.SMALL);
        return new Payroll(totals.values().stream().map(Cost::total).reduce(BigDecimal.ZERO, BigDecimal::add), people, missing, protect(totals.values()), null);
    }

    /** Junta os grupos pequenos e, se ainda assim forem poucos, também o menor dos demais: pela diferença daria para descobrir. */
    static List<Cost> protect(Collection<Cost> groups) {
        var sorted = groups.stream().sorted(Comparator.comparingLong(Cost::people)).toList();
        var shown = new ArrayList<Cost>();
        Cost small = null;
        for (var g : sorted) {
            if (g.people() < MINIMUM_GROUP || small != null && small.people() < MINIMUM_GROUP)
                small = small == null ? new Cost(null, "Grupos com menos de " + MINIMUM_GROUP + " pessoas", g.people(), g.total())
                        : new Cost(null, small.name(), small.people() + g.people(), small.total().add(g.total()));
            else shown.add(g);
        }
        shown.sort(Comparator.comparing(Cost::total).reversed());
        if (small != null) shown.add(small);
        return shown;
    }
}
