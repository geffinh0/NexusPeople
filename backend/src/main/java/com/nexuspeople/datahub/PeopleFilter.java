package com.nexuspeople.datahub;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Recorte de colaboradores. A lista de pessoas, os indicadores e os relatórios usam o mesmo, para que um número sempre
 * abra exatamente os registros que o compõem.
 *
 * <p>Quando o recorte tem datas, unidade, departamento, cargo e centro de custo são os da época, não os de hoje.
 *
 * @param status     situação de hoje, pelas datas; PRESENT reúne ativos e afastados
 * @param onDate     quem fazia parte do quadro no fim desse dia, pelas datas de admissão e desligamento
 * @param schedule   jornada ou turno, como está escrito no cadastro
 * @param absentFrom fonte cujo último arquivo deixou de trazer a pessoa
 */
public record PeopleFilter(String q, String status, UUID department, UUID unit, UUID position, UUID costCenter, UUID source, UUID importId,
                           Boolean conflicts, Boolean incomplete, Boolean undated, LocalDate hiredFrom, LocalDate hiredTo,
                           LocalDate terminatedFrom, LocalDate terminatedTo, LocalDate onDate, UUID absentFrom, String schedule) {
    /** Situação de hoje, pelas datas. O campo status sozinho não conta: ele não sabe que uma admissão ainda vai acontecer. */
    public static final String SITUATION = "employee_situation(e.status, e.hired_on, e.terminated_on, brazil_today())";
    /** Quem está no quadro hoje. */
    public static final String PRESENT = SITUATION + " in ('ACTIVE', 'ON_LEAVE')";
    /** Quem não pode ser colocado na linha do tempo. */
    public static final String UNDATED = "(e.status <> 'WITHDRAWN' and (e.hired_on is null or e.status = 'TERMINATED' and effective_termination(e.hired_on, e.terminated_on) is null))";

    public PeopleFilter {
        conflicts = Boolean.TRUE.equals(conflicts);
        incomplete = Boolean.TRUE.equals(incomplete);
        undated = Boolean.TRUE.equals(undated);
    }

    public static PeopleFilter of(UUID department, UUID unit) { return of(null, department, unit); }

    public static PeopleFilter of(String status, UUID department, UUID unit) {
        return new PeopleFilter(null, status, department, unit, null, null, null, null, false, false, false, null, null, null, null, null, null, null);
    }

    /** O que falta no cadastro, em palavras. O CPF só conta para quem pode preenchê-lo. */
    static String missing() {
        return "concat_ws(', ', case when e.hired_on is null then 'admissão' end, case when e.department_id is null then 'departamento' end,"
                + " case when e.unit_id is null then 'unidade' end, case when e.job_position_id is null then 'cargo' end"
                + (Actor.require().can(Permission.PEOPLE_SENSITIVE) ? ", case when e.cpf_index is null then 'CPF' end)" : ")");
    }

    static String incompleteSql() { return "(e.status <> 'WITHDRAWN' and e.anonymized_at is null and " + missing() + " <> '')"; }

    /** Condição sobre employee (alias e), já com a restrição de acesso de quem consulta. */
    public String where() {
        var where = new StringBuilder(" where true").append(scope());
        var words = words();
        if (!words.isEmpty()) {
            where.append(" and (true");
            for (int i = 0; i < words.size(); i++) where.append(" and search_key(e.full_name) like :q").append(i).append(" escape '!'");
            where.append(" or exists (select 1 from employee_external_id x where x.employee_id = e.id and lower(x.external_id) = :exact)");
            if (q.contains("@")) where.append(" or exists (select 1 from employee_claim c where c.employee_id = e.id and c.field = 'EMAIL' and c.value = :exact)");
            where.append(")");
        }
        if ("PRESENT".equals(status)) where.append(" and ").append(PRESENT);
        else if (status != null && !status.isBlank()) where.append(" and ").append(SITUATION).append(" = :status");
        boolean hired = hiredFrom != null || hiredTo != null, terminated = terminatedFrom != null || terminatedTo != null;
        if (!hired && !terminated && onDate == null) where.append(place("e"));
        if (source != null) where.append(" and exists (select 1 from employee_claim c where c.employee_id = e.id and c.source_id = :source)");
        if (importId != null) where.append(" and exists (select 1 from import_person i where i.employee_id = e.id and i.import_id = :import)");
        if (absentFrom != null) where.append(" and exists (select 1 from source_absence a where a.employee_id = e.id and a.source_id = :absentFrom)");
        if (schedule != null && !schedule.isBlank()) where.append(" and exists (select 1 from employee_claim c where c.employee_id = e.id and c.field = 'WORK_SCHEDULE' and c.selected and lower(c.value) = lower(:schedule))");
        if (conflicts) where.append(" and e.open_conflicts <> '{}'");
        if (incomplete) where.append(" and ").append(incompleteSql());
        if (undated) where.append(" and ").append(UNDATED);
        if (hired) where.append(slice("s.hired_on", hiredFrom == null ? "" : " and s.hired_on >= :hiredFrom", hiredTo == null ? "" : " and s.hired_on <= :hiredTo"));
        if (terminated) where.append(slice("s.terminated_on", terminatedFrom == null ? "" : " and s.terminated_on >= :terminatedFrom",
                terminatedTo == null ? "" : " and s.terminated_on <= :terminatedTo"));
        if (onDate != null) where.append(slice("cast(:onDate as date)", " and s.hired_on <= :onDate", " and (s.terminated_on is null or s.terminated_on > :onDate)"));
        return where.toString();
    }

    private String slice(String day, String from, String to) {
        return " and e.id in (select s.employee_id from employee_slice s where s.starts_on <= " + day + " and s.until > " + day + from + to + place("s") + ")";
    }

    /** @param alias employee, para hoje, ou employee_slice, para uma época */
    public String place(String alias) {
        return (department == null ? "" : " and " + alias + ".department_id = :department") + (unit == null ? "" : " and " + alias + ".unit_id = :unit")
                + (position == null ? "" : " and " + alias + ".job_position_id = :position") + (costCenter == null ? "" : " and " + alias + ".cost_center_id = :costCenter");
    }

    /** As palavras podem vir em qualquer ordem, com ou sem acento. */
    private List<String> words() {
        return q == null || q.isBlank() ? List.of() : Arrays.stream(EmployeeField.plain(q).split("\\s+")).filter(w -> !w.isEmpty()).limit(8).toList();
    }

    public Map<String, Object> params() {
        var params = scopeParams();
        var words = words();
        if (!words.isEmpty()) params.put("exact", q.trim().toLowerCase());
        for (int i = 0; i < words.size(); i++) params.put("q" + i, "%" + words.get(i).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        params.put("status", status);
        params.put("department", department);
        params.put("unit", unit);
        params.put("position", position);
        params.put("costCenter", costCenter);
        params.put("source", source);
        params.put("import", importId);
        params.put("hiredFrom", hiredFrom);
        params.put("hiredTo", hiredTo);
        params.put("terminatedFrom", terminatedFrom);
        params.put("terminatedTo", terminatedTo);
        params.put("onDate", onDate);
        params.put("absentFrom", absentFrom);
        params.put("schedule", schedule);
        return params;
    }

    /** Restrição por departamento e unidade de quem consulta. Vai em toda consulta a employee (alias e). */
    public static String scope() {
        var me = Actor.require();
        return (me.departmentIds().isEmpty() ? "" : " and e.department_id = any(:myDepartments)")
                + (me.unitIds().isEmpty() ? "" : " and e.unit_id = any(:myUnits)");
    }

    public static Map<String, Object> scopeParams() {
        var me = Actor.require();
        var params = new HashMap<String, Object>();
        if (!me.departmentIds().isEmpty()) params.put("myDepartments", me.departmentIds().toArray(UUID[]::new));
        if (!me.unitIds().isEmpty()) params.put("myUnits", me.unitIds().toArray(UUID[]::new));
        return params;
    }
}
