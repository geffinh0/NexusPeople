package com.nexuspeople.datahub;

import com.nexuspeople.access.Actor;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import com.nexuspeople.shared.Vault;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Férias por período aquisitivo e afastamentos. A situação e as datas do cadastro seguem pelo Hub, como qualquer outro dado. */
@RestController
@RequestMapping("/api")
@Transactional
public class AbsenceController {
    /** O motivo pode revelar a saúde da pessoa: fica cifrado e só sai em /sensitive. */
    enum Kind {
        SICKNESS("Doença", "SICK"), ACCIDENT("Acidente de trabalho", "SICK"), MATERNITY("Maternidade ou adoção", "NONE"), PATERNITY("Paternidade", "NONE"),
        MILITARY("Serviço militar", "PAUSE"), UNPAID("Licença sem remuneração", "PAUSE"), OTHER("Outro", "NONE");

        final String label, effect;
        Kind(String label, String effect) { this.label = label; this.effect = effect; }
    }

    record Vacation(UUID id, int number, LocalDate startsOn, LocalDate endsOn, int days, int soldDays) {}
    /** @param limitOn último dia para começar o que falta; nulo quando não falta nada */
    record Period(int number, LocalDate startsOn, LocalDate endsOn, LocalDate limitOn, int entitled, int used, boolean lost, boolean settled) {}
    /** @param returnedOn primeiro dia de volta ao trabalho */
    record Leave(UUID id, LocalDate startsOn, LocalDate expectedReturn, LocalDate returnedOn) {}
    record Absences(List<Period> periods, List<Vacation> vacations, List<Leave> leaves) {}
    /** @param number nulo escolhe o período mais antigo em aberto, como nas férias coletivas */
    record VacationInput(@Min(1) @Max(60) Integer number, @NotNull(message = "Informe o início.") LocalDate startsOn, @Min(value = 5, message = "Cada parte das férias tem ao menos 5 dias.") @Max(value = 30, message = "São no máximo 30 dias.") int days,
                         @Min(0) @Max(value = 10, message = "Só um terço das férias pode ser vendido.") int soldDays, boolean collective) {}
    record PeriodInput(@Min(0) @Max(30) int entitled, boolean settled) {}
    record LeaveInput(@NotNull(message = "Escolha o motivo.") Kind kind, @NotNull(message = "Informe o início.") LocalDate startsOn, LocalDate expectedReturn, LocalDate returnedOn) {}
    record Return(@NotNull(message = "Informe o dia da volta.") LocalDate day, boolean expected) {}
    /** @param warnings o que merece conferência, sem impedir o registro */
    record Saved(UUID id, List<String> warnings) {}
    record Away(UUID employeeId, String fullName, String department, String type, LocalDate startsOn, LocalDate returnsOn, boolean expected) {}

    private final JdbcClient db;
    private final EmployeeHub hub;
    private final ScheduledChanges changes;
    private final Vault vault;
    private final Audit audit;

    AbsenceController(JdbcClient db, EmployeeHub hub, ScheduledChanges changes, Vault vault, Audit audit) {
        this.db = db;
        this.hub = hub;
        this.changes = changes;
        this.vault = vault;
        this.audit = audit;
    }

    ////////////////////////////////////////////////////////////// consulta

    @GetMapping("/people/{id}/absences")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    @Transactional(readOnly = true)
    public Absences of(@PathVariable UUID id) {
        assertVisible(id);
        return new Absences(periods(id), db.sql("select v.id, v.number, v.starts_on, v.starts_on + v.days - 1 as ends_on, v.days, v.sold_days from vacation v join employee e on e.id = v.employee_id and e.hired_on = v.hired_on"
                + " where v.employee_id = :id order by v.starts_on desc").param("id", id).query(Vacation.class).list(),
                db.sql("select id, starts_on, expected_return, returned_on from employee_leave where employee_id = :id order by starts_on desc").param("id", id).query(Leave.class).list());
    }

    private List<Period> periods(UUID id) { return db.sql("select * from vacation_periods(:id) order by number desc").param("id", id).query(Period.class).list(); }

    /** O motivo de cada afastamento. A consulta fica registrada, como a de qualquer dado sensível. */
    @PostMapping("/people/{id}/leaves/sensitive")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW') and hasAuthority('PEOPLE_SENSITIVE')")
    public Map<UUID, String> reasons(@PathVariable UUID id) {
        assertVisible(id);
        audit.record("SENSITIVE_VIEWED", "PERSON", id, Map.of("fields", List.of("LEAVES")));
        return kinds(id);
    }

    private Map<UUID, String> kinds(UUID person) {
        var result = new HashMap<UUID, String>();
        db.sql("select id, kind from employee_leave where employee_id = :id").param("id", person).query(rs -> {
            var id = rs.getObject(1, UUID.class);
            result.put(id, Kind.valueOf(vault.decrypt(rs.getString(2), context(id))).label);
        });
        return result;
    }

    /** Para o relatório que o titular recebe. */
    public List<Map<String, Object>> exportLeaves(UUID person) {
        var kinds = kinds(person);
        return db.sql("select id, starts_on, expected_return, returned_on from employee_leave where employee_id = :id order by starts_on").param("id", person).query(Leave.class).list().stream().map(l -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("motivo", kinds.get(l.id()));
            row.put("início", l.startsOn().toString());
            row.put("volta prevista", l.expectedReturn() == null ? null : l.expectedReturn().toString());
            row.put("volta", l.returnedOn() == null ? null : l.returnedOn().toString());
            return row;
        }).toList();
    }

    /** Quem está ou estará fora em um intervalo. Não diz o motivo dos afastamentos. */
    @GetMapping("/absences")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    @Transactional(readOnly = true)
    public List<Away> between(@RequestParam LocalDate from, @RequestParam LocalDate to, @RequestParam(required = false) UUID department, @RequestParam(required = false) UUID unit) {
        if (to.isBefore(from) || to.isAfter(from.plusMonths(13))) throw ApiException.invalid("Escolha um intervalo de até 12 meses.");
        var filter = PeopleFilter.of("PRESENT", department, unit);
        return db.sql("select e.id as employee_id, e.full_name, d.name as department, x.type, x.starts_on, x.returns_on, x.expected from employee e left join department d on d.id = e.department_id join ("
                + "select employee_id, 'VACATION' as type, starts_on, starts_on + days as returns_on, false as expected from vacation"
                + " union all select employee_id, 'LEAVE', starts_on, coalesce(returned_on, expected_return), returned_on is null from employee_leave) x on x.employee_id = e.id" + filter.where()
                + " and x.starts_on <= :to and coalesce(x.returns_on, 'infinity') > :from order by x.starts_on, lower(e.full_name) limit 2000")
                .params(filter.params()).param("from", from).param("to", to).query(Away.class).list();
    }

    ////////////////////////////////////////////////////////////// férias

    @PostMapping("/people/{id}/vacations")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    @ResponseStatus(HttpStatus.CREATED)
    public Saved addVacation(@PathVariable UUID id, @Valid @RequestBody VacationInput body) {
        lock(id);
        var period = periods(id).stream().filter(p -> body.number() == null ? !p.lost() && !p.settled() && p.used() < p.entitled() : p.number() == body.number()).min(java.util.Comparator.comparing(Period::number))
                .orElseThrow(() -> ApiException.invalid(body.number() == null ? "Não há período de férias em aberto, ou falta a admissão no cadastro." : "Este período aquisitivo ainda não começou ou falta a admissão no cadastro."));
        if (period.lost()) throw ApiException.conflict("Este período não deu direito a férias.");
        if (period.settled()) throw ApiException.conflict("Este período está marcado como quitado.");
        int left = period.entitled() - period.used();
        if (body.days() + body.soldDays() > left) throw ApiException.invalid(left == 0 ? "Não restam dias neste período." : "Restam " + left + " dias neste período.");
        if (body.soldDays() * 3 > period.entitled()) throw ApiException.invalid("Só um terço das férias pode ser vendido.");
        if (!body.startsOn().isAfter(period.endsOn()) && !body.collective())
            throw ApiException.invalid("O período só se completa em " + brazilian(period.endsOn()) + ". Para férias coletivas ou antecipadas, marque a opção.");
        var parts = db.sql("select v.days from vacation v join employee e on e.id = v.employee_id and e.hired_on = v.hired_on where v.employee_id = :id and v.number = :number").param("id", id).param("number", period.number()).query(Integer.class).list();
        if (parts.size() >= 3) throw ApiException.invalid("As férias podem ser divididas em até três partes.");
        boolean last = parts.size() == 2 || body.days() + body.soldDays() == left;
        if (last && period.entitled() >= 14 && body.days() < 14 && parts.stream().allMatch(d -> d < 14)) throw ApiException.invalid("Uma das partes precisa ter ao menos 14 dias.");
        assertFree(id, body.startsOn(), body.startsOn().plusDays(body.days()), null);
        UUID saved = db.sql("""
                insert into vacation (tenant_id, employee_id, hired_on, number, starts_on, days, sold_days, created_by)
                select tenant_id, id, hired_on, :number, :starts, :days, :sold, ctx_user() from employee where id = :id returning id""")
                .param("id", id).param("number", period.number()).param("starts", body.startsOn()).param("days", body.days()).param("sold", body.soldDays()).query(UUID.class).single();
        announce(id);
        audit.record("VACATION_ADDED", "PERSON", id, Map.of("startsOn", body.startsOn().toString(), "days", body.days()));
        var warnings = new java.util.ArrayList<String>();
        if (period.limitOn() != null && body.startsOn().isAfter(period.limitOn())) warnings.add("O início passa do limite deste período; dias fora do prazo são pagos em dobro.");
        if (!db.sql("select business_day(cast(:day as date) + 1, e.tenant_id, e.unit_id) and business_day(cast(:day as date) + 2, e.tenant_id, e.unit_id) from employee e where e.id = :id")
                .param("day", body.startsOn()).param("id", id).query(Boolean.class).single()) warnings.add("O início cai a menos de dois dias de um fim de semana ou feriado. Confira o descanso semanal da pessoa.");
        return new Saved(saved, warnings);
    }

    @DeleteMapping("/people/{id}/vacations/{vacation}")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeVacation(@PathVariable UUID id, @PathVariable UUID vacation) {
        lock(id);
        var day = db.sql("delete from vacation where id = :vacation and employee_id = :id returning starts_on").param("vacation", vacation).param("id", id).query(LocalDate.class).optional().orElseThrow(ApiException::notFound);
        announce(id);
        audit.record("VACATION_REMOVED", "PERSON", id, Map.of("startsOn", day.toString()));
    }

    /** Dias de direito de um período, e se ele e os anteriores já foram resolvidos antes de a plataforma chegar. */
    @PutMapping("/people/{id}/vacation-periods/{number}")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePeriod(@PathVariable UUID id, @PathVariable int number, @Valid @RequestBody PeriodInput body) {
        lock(id);
        var period = periods(id).stream().filter(p -> p.number() == number).findFirst().orElseThrow(ApiException::notFound);
        if (body.entitled() < period.used()) throw ApiException.invalid("Já há " + period.used() + " dias registrados neste período.");
        // Reabrir um período reabre também os que foram quitados junto com ele, a partir dele.
        if (!body.settled()) {
            db.sql("update vacation_period p set settled = false from employee e where e.id = p.employee_id and e.hired_on = p.hired_on and p.employee_id = :id and p.number >= :number").param("id", id).param("number", number).update();
            if (period.settled() && number > 1) write(id, number - 1, null, true);
        }
        write(id, number, body.entitled(), body.settled());
        audit.record("VACATION_PERIOD_CHANGED", "PERSON", id, Map.of("number", number, "days", body.entitled(), "settled", body.settled()));
    }

    private void write(UUID id, int number, Integer entitled, boolean settled) {
        db.sql("""
                insert into vacation_period (tenant_id, employee_id, hired_on, number, entitled, settled) select tenant_id, id, hired_on, :number, coalesce(:entitled, 30), :settled from employee where id = :id
                on conflict (employee_id, hired_on, number) do update set entitled = coalesce(:entitled, vacation_period.entitled), settled = excluded.settled""")
                .param("id", id).param("number", number).param("entitled", entitled, java.sql.Types.INTEGER).param("settled", settled).update();
    }

    /** A próxima saída vai para o cadastro, de onde Vencimentos e as automações a leem. */
    private void announce(UUID id) {
        var next = db.sql("select min(starts_on) from vacation where employee_id = :id and starts_on >= brazil_today()").param("id", id).query((rs, i) -> new LocalDate[]{rs.getObject(1, LocalDate.class)}).single()[0];
        UUID manual = manual();
        if (next == null && !db.sql("select exists (select 1 from employee_claim where employee_id = :id and field = 'VACATION_STARTS_ON' and source_id = :source and value::date >= brazil_today())")
                .param("id", id).param("source", manual).query(Boolean.class).single()) return;
        var values = new EnumMap<EmployeeField, String>(EmployeeField.class);
        values.put(EmployeeField.VACATION_STARTS_ON, next == null ? null : next.toString());
        hub.record(id, EmployeeHub.Origin.manual(manual), values);
    }

    ////////////////////////////////////////////////////////////// afastamentos

    @PostMapping("/people/{id}/leaves")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    @ResponseStatus(HttpStatus.CREATED)
    public Saved addLeave(@PathVariable UUID id, @Valid @RequestBody LeaveInput body) {
        lock(id);
        var today = LocalDate.now(ScheduledChanges.BRAZIL);
        if (body.expectedReturn() != null && !body.expectedReturn().isAfter(body.startsOn()) || body.returnedOn() != null && !body.returnedOn().isAfter(body.startsOn())) throw ApiException.invalid("A volta precisa ser depois do início.");
        if (body.returnedOn() != null && body.returnedOn().isAfter(today)) throw ApiException.invalid("A volta ainda não aconteceu: informe-a como prevista.");
        if (body.startsOn().isAfter(today.plusYears(1))) throw ApiException.invalid("O início está a mais de um ano. Confira a data.");
        assertFree(id, body.startsOn(), body.returnedOn() != null ? body.returnedOn() : body.expectedReturn(), null);
        UUID leave = UUID.randomUUID();
        db.sql("insert into employee_leave (id, tenant_id, employee_id, kind, effect, starts_on, expected_return, returned_on, created_by) values (:leave, ctx_tenant(), :id, :kind, :effect, :starts, :expected, :returned, ctx_user())")
                .param("leave", leave).param("id", id).param("kind", vault.encrypt(body.kind().name(), context(leave))).param("effect", body.kind().effect)
                .param("starts", body.startsOn()).param("expected", body.expectedReturn(), java.sql.Types.DATE).param("returned", body.returnedOn(), java.sql.Types.DATE).update();
        List<String> warnings = List.of();
        if (body.returnedOn() == null) {
            var values = away(body.expectedReturn());
            if (body.startsOn().isAfter(today)) changes.add(id, manual(), values, body.startsOn(), null, leave);
            else warnings = status(id, values);
        }
        audit.record("LEAVE_ADDED", "PERSON", id, Map.of("startsOn", body.startsOn().toString()));
        return new Saved(leave, warnings);
    }

    /** Registra a volta ou muda a previsão dela. */
    @PostMapping("/people/{id}/leaves/{leave}/return")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    public Saved back(@PathVariable UUID id, @PathVariable UUID leave, @Valid @RequestBody Return body) {
        lock(id);
        var current = db.sql("select id, starts_on, expected_return, returned_on from employee_leave where id = :leave and employee_id = :id").param("leave", leave).param("id", id).query(Leave.class).optional().orElseThrow(ApiException::notFound);
        var today = LocalDate.now(ScheduledChanges.BRAZIL);
        if (current.returnedOn() != null) throw ApiException.conflict("A volta já foi registrada.");
        if (!body.day().isAfter(current.startsOn())) throw ApiException.invalid("A volta precisa ser depois do início.");
        if (!body.expected() && body.day().isAfter(today)) throw ApiException.invalid("A volta ainda não aconteceu: informe-a como prevista.");
        assertFree(id, current.startsOn(), body.day(), leave);
        db.sql("update employee_leave set " + (body.expected() ? "expected_return" : "returned_on") + " = :day where id = :leave").param("day", body.day()).param("leave", leave).update();
        List<String> warnings = List.of();
        if (!current.startsOn().isAfter(today)) warnings = status(id, body.expected() ? away(body.day()) : present());
        else {
            db.sql("delete from scheduled_change where leave_id = :leave and status = 'PENDING'").param("leave", leave).update();
            changes.add(id, manual(), away(body.day()), current.startsOn(), null, leave);
        }
        audit.record(body.expected() ? "LEAVE_CHANGED" : "LEAVE_ENDED", "PERSON", id, Map.of("startsOn", current.startsOn().toString()));
        return new Saved(leave, warnings);
    }

    @DeleteMapping("/people/{id}/leaves/{leave}")
    @PreAuthorize("hasAuthority('PEOPLE_EDIT')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeLeave(@PathVariable UUID id, @PathVariable UUID leave) {
        lock(id);
        var gone = db.sql("delete from employee_leave where id = :leave and employee_id = :id returning id, starts_on, expected_return, returned_on").param("leave", leave).param("id", id).query(Leave.class).optional().orElseThrow(ApiException::notFound);
        if (gone.returnedOn() == null && !gone.startsOn().isAfter(LocalDate.now(ScheduledChanges.BRAZIL))) status(id, present());
        audit.record("LEAVE_REMOVED", "PERSON", id, Map.of("startsOn", gone.startsOn().toString()));
    }

    private static Map<EmployeeField, String> away(LocalDate expected) {
        var values = new EnumMap<EmployeeField, String>(EmployeeField.class);
        values.put(EmployeeField.STATUS, "ON_LEAVE");
        values.put(EmployeeField.LEAVE_ENDS_ON, expected == null ? null : expected.toString());
        return values;
    }

    private static Map<EmployeeField, String> present() {
        var values = away(null);
        values.put(EmployeeField.STATUS, "ACTIVE");
        return values;
    }

    /** A situação do cadastro pode vir de uma fonte que vale mais; nesse caso, avisa em vez de fingir que mudou. */
    private List<String> status(UUID id, Map<EmployeeField, String> values) {
        hub.record(id, EmployeeHub.Origin.manual(manual()), values);
        return db.sql("select status from employee where id = :id").param("id", id).query(String.class).single().equals(values.get(EmployeeField.STATUS)) ? List.of()
                : List.of("O registro foi feito, mas a situação no cadastro continua a de outra fonte.");
    }

    ////////////////////////////////////////////////////////////// apoio

    /** Ninguém tira férias afastado, nem duas vezes ao mesmo tempo. until é o primeiro dia de volta; nulo, sem previsão. */
    private void assertFree(UUID id, LocalDate from, LocalDate until, UUID except) {
        db.sql("select type from (select 'férias' as type, starts_on, starts_on + days as until, null::uuid as leave from vacation where employee_id = :id"
                + " union all select 'um afastamento', starts_on, coalesce(returned_on, expected_return, 'infinity'), id from employee_leave where employee_id = :id) x"
                + " where x.starts_on < coalesce(cast(:until as date), 'infinity') and x.until > :from and (x.leave is null or x.leave is distinct from cast(:except as uuid)) limit 1")
                .param("id", id).param("from", from).param("until", until, java.sql.Types.DATE).param("except", except, java.sql.Types.OTHER).query(String.class).optional().ifPresent(type -> {
                    throw ApiException.conflict("Já há " + type + " nessas datas.");
                });
    }

    private void lock(UUID id) {
        assertVisible(id);
        if (db.sql("select anonymized_at is not null from employee where id = :id for update").param("id", id).query(Boolean.class).single())
            throw ApiException.conflict("Este cadastro foi anonimizado e não pode mais ser alterado.");
    }

    private void assertVisible(UUID id) {
        if (db.sql("select 1 from employee e where e.id = :id" + PeopleFilter.scope()).params(PeopleFilter.scopeParams()).param("id", id).query(Integer.class).optional().isEmpty()) throw ApiException.notFound();
    }

    private UUID manual() { return db.sql("select id from data_source where builtin").query(UUID.class).single(); }
    private static String brazilian(LocalDate day) { return java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy").format(day); }
    private static String context(UUID leave) { return Actor.require().tenantId() + "|" + leave + "|leave"; }
}
