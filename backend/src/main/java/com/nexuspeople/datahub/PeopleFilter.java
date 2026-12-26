package com.nexuspeople.datahub;

import com.nexuspeople.access.Actor;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Recorte de colaboradores. A lista de pessoas, os indicadores e os relatórios usam o mesmo, para que um número sempre
 * abra exatamente os registros que o compõem.
 *
 * @param onDate quem fazia parte do quadro no fim desse dia, pelas datas de admissão e desligamento
 */
public record PeopleFilter(String q, String status, UUID department, UUID unit, UUID position, UUID costCenter, UUID source, UUID importId,
                           Boolean conflicts, Boolean incomplete, Boolean undated, LocalDate hiredFrom, LocalDate hiredTo,
                           LocalDate terminatedFrom, LocalDate terminatedTo, LocalDate onDate) {
    static final String INCOMPLETE = "(e.department_id is null or e.unit_id is null or e.job_position_id is null or e.hired_on is null or e.cpf_index is null)";
    /** Quem não pode ser colocado na linha do tempo. */
    public static final String UNDATED = "(e.hired_on is null or e.status = 'TERMINATED' and e.terminated_on is null)";

    public PeopleFilter {
        conflicts = Boolean.TRUE.equals(conflicts);
        incomplete = Boolean.TRUE.equals(incomplete);
        undated = Boolean.TRUE.equals(undated);
    }

    public static PeopleFilter of(UUID department, UUID unit) {
        return new PeopleFilter(null, null, department, unit, null, null, null, null, false, false, false, null, null, null, null, null);
    }

    /** Condição sobre employee (alias e), já com a restrição de acesso de quem consulta. */
    public String where() {
        var where = new StringBuilder(" where true").append(scope());
        if (q != null && !q.isBlank()) where.append(" ").append("""
                and (lower(e.full_name) like :q escape '!' or exists (select 1 from employee_external_id x
                      where x.employee_id = e.id and lower(x.external_id) = :exact))""");
        if (status != null && !status.isBlank()) where.append(" and e.status = :status");
        if (department != null) where.append(" and e.department_id = :department");
        if (unit != null) where.append(" and e.unit_id = :unit");
        if (position != null) where.append(" and e.job_position_id = :position");
        if (costCenter != null) where.append(" and e.cost_center_id = :costCenter");
        if (source != null) where.append(" and exists (select 1 from employee_claim c where c.employee_id = e.id and c.source_id = :source)");
        if (importId != null) where.append(" and exists (select 1 from employee_claim c where c.employee_id = e.id and c.import_id = :import)");
        if (conflicts) where.append(" and e.open_conflicts <> '{}'");
        if (incomplete) where.append(" and ").append(INCOMPLETE);
        if (undated) where.append(" and ").append(UNDATED);
        else if (hiredFrom != null || hiredTo != null || terminatedFrom != null || terminatedTo != null || onDate != null)
            where.append(" and not ").append(UNDATED);
        if (hiredFrom != null) where.append(" and e.hired_on >= :hiredFrom");
        if (hiredTo != null) where.append(" and e.hired_on <= :hiredTo");
        if (terminatedFrom != null) where.append(" and e.terminated_on >= :terminatedFrom");
        if (terminatedTo != null) where.append(" and e.terminated_on <= :terminatedTo");
        if (onDate != null) where.append(" and e.hired_on <= :onDate and (e.terminated_on is null or e.terminated_on > :onDate)");
        return where.toString();
    }

    public Map<String, Object> params() {
        var params = scopeParams();
        if (q != null && !q.isBlank()) {
            String exact = q.trim().toLowerCase();
            params.put("exact", exact);
            params.put("q", "%" + exact.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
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
