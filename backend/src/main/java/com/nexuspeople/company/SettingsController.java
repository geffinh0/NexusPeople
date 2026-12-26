package com.nexuspeople.company;

import com.nexuspeople.access.Actor;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Regras que cada empresa ajusta e os feriados que os prazos precisam respeitar. */
@RestController
@Transactional
public class SettingsController {
    /** @param trialFirstDays primeiro período da experiência; igual ao total quando não há prorrogação */
    public record Settings(boolean calculateDeadlines, @Min(0) @Max(value = 90, message = "A experiência pode ter até 90 dias.") int trialFirstDays,
                           @Min(0) @Max(value = 90, message = "A experiência pode ter até 90 dias.") int trialTotalDays, boolean blockSelfApproval,
                           @Min(1) @Max(100) int retentionEmployeeYears, @Min(1) @Max(120) int retentionCandidateMonths, Boolean confirmErasure) {}
    record Holiday(UUID id, LocalDate day, String name, UUID unitId, String unit, boolean yearly) {}
    record HolidayInput(@NotNull(message = "Informe o dia.") LocalDate day, @NotBlank(message = "Informe o nome.") @Size(max = 100) String name, UUID unitId, boolean yearly) {}

    private final JdbcClient db;
    private final Audit audit;

    SettingsController(JdbcClient db, Audit audit) {
        this.db = db;
        this.audit = audit;
    }

    @GetMapping("/api/company/settings")
    @PreAuthorize("hasAuthority('MEMBER')")
    @Transactional(readOnly = true)
    public Settings settings() {
        return db.sql("select calculate_deadlines, trial_first_days, trial_total_days, block_self_approval, retention_employee_years, retention_candidate_months, confirm_erasure from company_setting")
                .query(Settings.class).single();
    }

    @PutMapping("/api/company/settings")
    @PreAuthorize("hasAuthority('COMPANY_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@Valid @RequestBody Settings body) {
        if (body.trialFirstDays() > body.trialTotalDays()) throw ApiException.invalid("O primeiro período da experiência não pode passar do total.");
        var before = settings();
        db.sql("""
                update company_setting set calculate_deadlines = :calculate, trial_first_days = :first, trial_total_days = :total, block_self_approval = :block,
                    retention_employee_years = :years, retention_candidate_months = :months, confirm_erasure = coalesce(:erasure, confirm_erasure)""")
                .param("calculate", body.calculateDeadlines()).param("first", body.trialFirstDays()).param("total", body.trialTotalDays()).param("block", body.blockSelfApproval())
                .param("years", body.retentionEmployeeYears()).param("months", body.retentionCandidateMonths()).param("erasure", body.confirmErasure(), java.sql.Types.BOOLEAN).update();
        var changed = new LinkedHashMap<String, Object>();
        var old = values(before);
        values(settings()).forEach((name, value) -> { if (!value.equals(old.get(name))) changed.put(name, old.get(name) + " → " + value); });
        if (!changed.isEmpty()) audit.record("SETTINGS_CHANGED", "COMPANY", null, changed);
    }

    private static Map<String, Object> values(Settings s) {
        return Map.of("calculateDeadlines", yes(s.calculateDeadlines()), "trialFirstDays", s.trialFirstDays(), "trialTotalDays", s.trialTotalDays(), "blockSelfApproval", yes(s.blockSelfApproval()),
                "retentionEmployeeYears", s.retentionEmployeeYears(), "retentionCandidateMonths", s.retentionCandidateMonths(), "confirmErasure", yes(s.confirmErasure()));
    }

    private static String yes(boolean value) { return value ? "sim" : "não"; }

    @GetMapping("/api/holidays")
    @PreAuthorize("hasAuthority('MEMBER')")
    @Transactional(readOnly = true)
    public List<Holiday> holidays() {
        return db.sql("select h.id, h.day, h.name, h.unit_id, u.name as unit, h.yearly from holiday h left join unit u on u.id = h.unit_id order by h.yearly desc, case when h.yearly then to_char(h.day, 'MM-DD') else h.day::text end, h.name")
                .query(Holiday.class).list();
    }

    /** Vale para os prazos calculados daqui em diante; tarefas já criadas mantêm a data. */
    @PostMapping("/api/holidays")
    @PreAuthorize("hasAuthority('ORG_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public void addHoliday(@Valid @RequestBody HolidayInput body) {
        assertUnit(body.unitId());
        if (body.unitId() != null && !db.sql("select exists (select 1 from unit where id = :id)").param("id", body.unitId()).query(Boolean.class).single())
            throw ApiException.invalid("Escolha uma unidade que exista.");
        if (db.sql("insert into holiday (tenant_id, day, name, unit_id, yearly) values (ctx_tenant(), :day, :name, :unit, :yearly) on conflict do nothing")
                .param("day", body.day()).param("name", body.name().strip()).param("unit", body.unitId(), java.sql.Types.OTHER).param("yearly", body.yearly()).update() == 0)
            throw ApiException.conflict("Já existe um feriado nesse dia.");
        audit.record("HOLIDAY_ADDED", "HOLIDAY", null, Map.of("name", body.name().strip(), "day", body.day().toString()));
    }

    @DeleteMapping("/api/holidays/{id}")
    @PreAuthorize("hasAuthority('ORG_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeHoliday(@PathVariable UUID id) {
        assertUnit(db.sql("select unit_id from holiday where id = :id").param("id", id).query((rs, i) -> new UUID[]{rs.getObject(1, UUID.class)}).optional().orElseThrow(ApiException::notFound)[0]);
        String name = db.sql("delete from holiday where id = :id returning name").param("id", id).query(String.class).optional().orElseThrow(ApiException::notFound);
        audit.record("HOLIDAY_REMOVED", "HOLIDAY", id, Map.of("name", name));
    }

    /** Um feriado muda prazos: quem só vê uma unidade cuida só dos dela. */
    private static void assertUnit(UUID unit) {
        var me = Actor.require();
        if (!me.departmentIds().isEmpty() || !me.unitIds().isEmpty() && (unit == null || !me.unitIds().contains(unit)))
            throw ApiException.forbidden("O seu acesso é restrito; você só pode cuidar dos feriados das suas unidades.");
    }
}
