package com.nexuspeople.datahub;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Confere uma fonte com outra: quem só aparece em uma delas e onde as duas dizem coisas diferentes. */
@RestController
@Transactional(readOnly = true)
public class CompareController {
    private static final int MAX = 500;
    record Person(UUID id, String fullName, String department, String status) {}
    /** @param a e b: nulos quando o campo é sensível; a divergência aparece, os valores não */
    record Difference(UUID id, String fullName, EmployeeField field, String label, String a, String b) {}
    record Comparison(long both, List<Person> onlyA, long totalOnlyA, List<Person> onlyB, long totalOnlyB, List<Difference> differences, long totalDifferences) {}

    private final JdbcClient db;

    CompareController(JdbcClient db) { this.db = db; }

    @GetMapping("/api/sources/compare")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW') and hasAuthority('SOURCES_VIEW')")
    public Comparison compare(@RequestParam UUID a, @RequestParam UUID b) {
        var params = PeopleFilter.scopeParams();
        params.put("a", a);
        params.put("b", b);
        params.put("max", MAX);
        String differs = " from employee e join employee_claim x on x.employee_id = e.id and x.source_id = :a join employee_claim y on y.employee_id = e.id"
                + " and y.source_id = :b and y.field = x.field and y.compare_key <> x.compare_key where " + PEOPLE + PeopleFilter.scope();
        String name = "(select name from (select id, name from unit union all select id, name from department union all select id, name from job_position union all select id, name from cost_center) r where r.id::text = %s.value)";
        var differences = db.sql("select e.id, e.full_name, x.field, coalesce(" + name.formatted("x") + ", x.value) as a, coalesce(" + name.formatted("y") + ", y.value) as b"
                + differs + " order by lower(e.full_name), x.field limit :max").params(params).query((rs, i) -> {
            var field = EmployeeField.valueOf(rs.getString("field"));
            return new Difference(rs.getObject("id", UUID.class), rs.getString("full_name"), field, field.label,
                    field.sensitive ? null : rs.getString("a"), field.sensitive ? null : rs.getString("b"));
        }).list();
        return new Comparison(count(in("a") + " and " + in("b"), params), people("a", "b", params), count(in("a") + " and not " + in("b"), params),
                people("b", "a", params), count(in("b") + " and not " + in("a"), params), differences,
                db.sql("select count(*)" + differs).params(params).query(Long.class).single());
    }

    /** Quem está ou vai entrar no quadro: a admissão prevista também precisa bater entre as fontes. */
    private static final String PEOPLE = PeopleFilter.SITUATION + " in ('ACTIVE', 'ON_LEAVE', 'UPCOMING')";

    /** Quem deixou de vir no último arquivo da fonte não está mais nela, mesmo que o dado antigo continue guardado. */
    private static String in(String source) { return "(not exists (select 1 from source_absence s where s.employee_id = e.id and s.source_id = :" + source + ") and exists (select 1 from employee_claim c where c.employee_id = e.id and c.source_id = :" + source + "))"; }

    private long count(String condition, java.util.Map<String, Object> params) {
        return db.sql("select count(*) from employee e where " + PEOPLE + PeopleFilter.scope() + " and " + condition).params(params).query(Long.class).single();
    }

    private List<Person> people(String inside, String outside, java.util.Map<String, Object> params) {
        return db.sql("select e.id, e.full_name, d.name as department, " + PeopleFilter.SITUATION + " as status from employee e left join department d on d.id = e.department_id where "
                + PEOPLE + PeopleFilter.scope() + " and " + in(inside) + " and not " + in(outside) + " order by lower(e.full_name) limit :max")
                .params(params).query(Person.class).list();
    }
}
