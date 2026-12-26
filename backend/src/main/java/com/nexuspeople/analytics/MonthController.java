package com.nexuspeople.analytics;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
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
import java.util.List;
import java.util.Map;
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
    record Payroll(BigDecimal total, long people, long withoutSalary, List<AnalyticsController.Cost> departments) {}

    private final JdbcClient db;
    private final AnalyticsController analytics;
    private final Vault vault;
    private final Audit audit;
    private final ObjectMapper json;

    MonthController(JdbcClient db, AnalyticsController analytics, Vault vault, Audit audit, ObjectMapper json) {
        this.db = db;
        this.analytics = analytics;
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

    /** Fechar de novo substitui o retrato. Os salários são os de agora, então só o mês atual e o anterior podem ser fechados. */
    @PostMapping
    @PreAuthorize("hasAuthority('PEOPLE_VIEW') and hasAuthority('PAYROLL_TOTALS')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void close(@Valid @RequestBody Close body) {
        assertWholeCompany();
        var now = YearMonth.now(ZoneId.of("America/Sao_Paulo"));
        if (body.month().isAfter(now) || body.month().isBefore(now.minusMonths(1))) throw ApiException.invalid("Só é possível fechar o mês atual ou o anterior.");
        var total = analytics.analytics(body.month(), body.month(), null, null).total();
        var costs = analytics.payroll(null, null);
        var month = body.month().atDay(1);
        db.sql("""
                insert into month_closing (tenant_id, month, headcount, hires, terminations, payroll, closed_by)
                values (ctx_tenant(), :month, :headcount, :hires, :terminations, :payroll, ctx_user())
                on conflict (tenant_id, month) do update set headcount = excluded.headcount, hires = excluded.hires, terminations = excluded.terminations,
                    payroll = excluded.payroll, closed_by = excluded.closed_by, closed_at = now()""")
                .param("month", month).param("headcount", total.closing()).param("hires", total.hires()).param("terminations", total.terminations())
                .param("payroll", vault.encrypt(json.writeValueAsBytes(new Payroll(costs.total(), costs.people(), costs.withoutSalary(), costs.departments())), context(month))).update();
        audit.record("MONTH_CLOSED", "MONTH", null, Map.of("month", body.month().toString()));
    }

    private static String context(LocalDate month) { return Actor.require().tenantId() + "|" + month + "|month"; }

    private static void assertWholeCompany() {
        var me = Actor.require();
        if (!me.departmentIds().isEmpty() || !me.unitIds().isEmpty()) throw ApiException.forbidden("O fechamento é da empresa toda e o seu acesso é restrito.");
    }
}
