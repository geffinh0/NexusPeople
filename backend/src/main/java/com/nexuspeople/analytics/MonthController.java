package com.nexuspeople.analytics;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.datahub.EmployeeField;
import com.nexuspeople.datahub.EmployeeHub;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import com.nexuspeople.shared.Vault;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

/**
 * Fechamento do mês: um retrato do quadro e do total de salários, que não muda quando os cadastros são corrigidos depois.
 * É a base da comparação de um mês com o outro.
 */
@RestController
@RequestMapping("/api/months")
@Transactional
public class MonthController {
    record Close(@NotNull YearMonth month) {}
    /** @param payroll nulo para quem não pode ver custos ou quando o mês foi fechado por alguém sem esse acesso */
    record Month(LocalDate month, long headcount, long hires, long terminations, Payroll payroll, String closedBy, OffsetDateTime closedAt) {}
    /** @param estimated de quantas pessoas o salário daquele mês não era conhecido e foi usado o primeiro informado depois; nulo nos fechamentos antigos, feitos com os salários do dia */
    record Payroll(BigDecimal total, long people, long withoutSalary, List<AnalyticsController.Cost> departments, Long estimated) {}

    private final JdbcClient db;
    private final AnalyticsController analytics;
    private final EmployeeHub hub;
    private final Vault vault;
    private final Audit audit;
    private final ObjectMapper json;

    MonthController(JdbcClient db, AnalyticsController analytics, EmployeeHub hub, Vault vault, Audit audit, ObjectMapper json) {
        this.db = db;
        this.analytics = analytics;
        this.hub = hub;
        this.vault = vault;
        this.audit = audit;
        this.json = json;
    }

    /** Os números são da empresa toda, por isso não atende quem tem acesso restrito. */
    @GetMapping
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    @Transactional(readOnly = true)
    public List<Month> list() {
        assertWholeCompany();
        boolean costs = Actor.require().can(Permission.PAYROLL_TOTALS);
        return db.sql("select c.*, m.display_name from month_closing c left join membership m on m.user_id = c.closed_by order by month desc limit 60")
                .query((rs, i) -> {
                    var month = rs.getObject("month", LocalDate.class);
                    byte[] sealed = rs.getBytes("payroll");
                    return new Month(month, rs.getLong("headcount"), rs.getLong("hires"), rs.getLong("terminations"),
                            sealed == null || !costs ? null : json.readValue(new String(vault.decrypt(sealed, context(month)), StandardCharsets.UTF_8), Payroll.class),
                            rs.getString("display_name"), rs.getObject("closed_at", OffsetDateTime.class));
                }).list();
    }

    /** Fechar de novo substitui o retrato. Os salários são os da competência, então uma correção na folha do mês entra ao fechar outra vez. */
    @PostMapping
    @PreAuthorize("hasAuthority('PEOPLE_VIEW') and hasAuthority('PAYROLL_TOTALS')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void close(@Valid @RequestBody Close body) {
        assertWholeCompany();
        var now = YearMonth.now(ZoneId.of("America/Sao_Paulo"));
        if (body.month().isAfter(now) || body.month().isBefore(now.minusMonths(1))) throw ApiException.invalid("Só é possível fechar o mês atual ou o anterior.");
        var total = analytics.analytics(body.month(), body.month(), null, null).total();
        var costs = payroll(body.month(), now);
        var month = body.month().atDay(1);
        db.sql("""
                insert into month_closing (tenant_id, month, headcount, hires, terminations, payroll, closed_by)
                values (ctx_tenant(), :month, :headcount, :hires, :terminations, :payroll, ctx_user())
                on conflict (tenant_id, month) do update set headcount = excluded.headcount, hires = excluded.hires, terminations = excluded.terminations,
                    payroll = excluded.payroll, closed_by = excluded.closed_by, closed_at = now()""")
                .param("month", month).param("headcount", total.closing()).param("hires", total.hires()).param("terminations", total.terminations())
                .param("payroll", vault.encrypt(json.writeValueAsBytes(costs), context(month))).update();
        audit.record("MONTH_CLOSED", "MONTH", null, Map.of("month", body.month().toString()));
    }

    /**
     * Quem estava no quadro no fim do mês, no departamento de então e com o salário que valia: o último informado até aquele mês.
     * Um valor que veio de uma folha importada vale desde a competência dela, não desde o dia da importação;
     * e uma mudança registrada com data vale desde essa data.
     */
    private Payroll payroll(YearMonth month, YearMonth now) {
        var today = LocalDate.now(ZoneId.of("America/Sao_Paulo"));
        var people = new LinkedHashMap<UUID, AnalyticsController.Salary>();
        db.sql("""
                select distinct on (s.employee_id) s.employee_id, s.department_id, d.name from employee_slice s left join department d on d.id = s.department_id
                where s.hired_on <= :last and (s.terminated_on is null or s.terminated_on > :last) and s.starts_on <= :last and s.until > :last order by s.employee_id, s.hired_on desc""")
                .param("last", month.equals(now) ? today : month.atEndOfMonth()).query(rs -> {
            people.put(rs.getObject(1, UUID.class), new AnalyticsController.Salary(rs.getObject(2, UUID.class), rs.getString(3), null));
        });
        var estimated = new long[1];
        // Antes de tudo o último valor até o mês; na falta dele, o primeiro depois; por fim, o que está no cadastro.
        db.sql("""
                select distinct on (employee_id) employee_id, value, month > :month as later from (
                  select h.employee_id, h.value, h.id, coalesce(i.reference_month, date_trunc('month', h.effective_on)::date, date_trunc('month', h.at at time zone 'America/Sao_Paulo')::date) as month
                  from employee_change h left join import_run i on i.id = h.import_id where h.field = 'SALARY' and h.applied and h.employee_id = any(:people)
                  union all select c.employee_id, c.value, 0, 'infinity' from employee_claim c where c.field = 'SALARY' and c.selected and c.employee_id = any(:people)) x
                order by employee_id, month > :month, case when month <= :month then month end desc, case when month <= :month then id end desc, month, id""")
                .param("month", month.atDay(1)).param("people", people.keySet().toArray(UUID[]::new)).query(rs -> {
            if (rs.getString("value") == null) return; // retirado da fonte: naquele mês não havia salário informado
            UUID id = rs.getObject("employee_id", UUID.class);
            if (rs.getBoolean("later")) estimated[0]++;
            var value = new BigDecimal(hub.open(id, EmployeeField.SALARY, rs.getString("value")));
            people.computeIfPresent(id, (k, s) -> new AnalyticsController.Salary(s.department(), s.name(), value));
        });
        var sum = AnalyticsController.sum(people.values());
        return new Payroll(sum.total(), sum.people(), sum.withoutSalary(), sum.departments(), estimated[0]);
    }

    private static String context(LocalDate month) { return Actor.require().tenantId() + "|" + month + "|month"; }

    private static void assertWholeCompany() {
        var me = Actor.require();
        if (!me.departmentIds().isEmpty() || !me.unitIds().isEmpty()) throw ApiException.forbidden("O fechamento é da empresa toda e o seu acesso é restrito.");
    }
}
