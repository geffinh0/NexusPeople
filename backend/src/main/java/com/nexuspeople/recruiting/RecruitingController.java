package com.nexuspeople.recruiting;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.datahub.EmployeeField;
import com.nexuspeople.datahub.PeopleController;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.operations.ProcessController;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Vagas e candidatos, até a contratação virar um cadastro em Pessoas. */
@RestController
@Transactional
public class RecruitingController {
    enum VacancyStatus { OPEN, PAUSED, FILLED, CANCELLED }
    enum Stage {
        NEW("Recebido"), SCREENING("Triagem"), INTERVIEW("Entrevista"), OFFER("Proposta"), HIRED("Contratado"), REJECTED("Não selecionado"), WITHDRAWN("Desistiu");

        final String label;
        Stage(String label) { this.label = label; }
    }

    record Vacancy(UUID id, String title, String description, UUID departmentId, String department, UUID unitId, String unit, UUID positionId, String position, int openings, UUID ownerId, String owner,
                   VacancyStatus status, LocalDate openedOn, LocalDate targetOn, LocalDate closedOn, boolean late, int inProgress, int hired) {}
    record VacancyInput(@NotBlank(message = "Dê um título.") @Size(max = 150) String title, @Size(max = 5000) String description, UUID departmentId, UUID unitId, UUID positionId,
                        @Min(value = 1, message = "Informe quantas posições.") @Max(500) int openings, UUID ownerId, LocalDate openedOn, LocalDate targetOn, @NotNull VacancyStatus status) {}
    record Candidate(UUID id, UUID vacancyId, String name, String email, String phone, String origin, Stage stage, UUID employeeId, OffsetDateTime createdAt, OffsetDateTime stageAt, int documents) {}
    record CandidateInput(@NotBlank(message = "Informe o nome.") @Size(max = 200) String name, @Email(message = "E-mail inválido.") @Size(max = 200) String email, @Pattern(regexp = "|[+()\\d .\\-/]{8,50}", message = "Confira o telefone: use só números, com o DDD.") String phone,
                          @Size(max = 100) String origin) {}
    record Event(String kind, String body, String actor, OffsetDateTime createdAt) {}
    record VacancyDetail(Vacancy vacancy, List<Candidate> candidates) {}
    record CandidateDetail(Candidate candidate, Vacancy vacancy, List<Event> events) {}
    record Move(@NotNull Stage stage, @Size(max = 2000) String note) {}
    record Note(@NotBlank(message = "Escreva o comentário.") @Size(max = 5000) String body) {}
    /**
     * @param templateId processo a iniciar para a pessoa, normalmente a admissão
     * @param fields     informações que o modelo do processo pede
     * @param employeeId cadastro que já existe, de quem trabalhou na empresa e está voltando
     */
    record Hire(@NotNull(message = "Informe a admissão.") LocalDate hiredOn, UUID templateId, boolean sameName, Map<String, @Size(max = 1000) String> fields, UUID employeeId) {}
    /** @param pendingProcesses em andamento para a pessoa e que quem desfez não pode cancelar */
    record Undone(long pendingProcesses) {}
    record Created(UUID id) {}
    record Hired(UUID employeeId, UUID processId) {}
    record Origin(String name, long candidates, long hired) {}
    /** @param averageDays da abertura da vaga à contratação, nos últimos 12 meses */
    record Summary(long open, long remaining, long late, long inProgress, long hired, Double averageDays, List<Origin> origins) {}

    private static final java.time.ZoneId BRAZIL = java.time.ZoneId.of("America/Sao_Paulo");
    private final JdbcClient db;
    private final PeopleController people;
    private final ProcessController processes;
    private final Audit audit;

    RecruitingController(JdbcClient db, PeopleController people, ProcessController processes, Audit audit) {
        this.db = db;
        this.people = people;
        this.processes = processes;
        this.audit = audit;
    }

    /** Vagas (alias v) dentro do recorte de quem consulta. */
    public static String scope() {
        var me = Actor.require();
        return (me.departmentIds().isEmpty() ? "" : " and v.department_id = any(:myDepartments)") + (me.unitIds().isEmpty() ? "" : " and v.unit_id = any(:myUnits)");
    }

    private static Map<String, Object> params() {
        var me = Actor.require();
        var params = new HashMap<String, Object>();
        if (!me.departmentIds().isEmpty()) params.put("myDepartments", me.departmentIds().toArray(UUID[]::new));
        if (!me.unitIds().isEmpty()) params.put("myUnits", me.unitIds().toArray(UUID[]::new));
        return params;
    }

    private static final String VACANCY = """
            select v.id, v.title, v.description, v.department_id, d.name as department, v.unit_id, u.name as unit, v.job_position_id as position_id, p.name as position, v.openings, v.owner_id, m.display_name as owner,
                   v.status, v.opened_on, v.target_on, v.closed_on, v.status = 'OPEN' and coalesce(v.target_on < brazil_today(), false) as late, c.in_progress, c.hired
            from vacancy v left join department d on d.id = v.department_id left join unit u on u.id = v.unit_id left join job_position p on p.id = v.job_position_id
            left join membership m on m.user_id = v.owner_id
            cross join lateral (select count(*) filter (where stage in ('NEW', 'SCREENING', 'INTERVIEW', 'OFFER')) as in_progress, count(*) filter (where stage = 'HIRED' and joined(employee_id)) as hired
                                from candidate where vacancy_id = v.id) c""";
    private static final String CANDIDATE = "select c.id, c.vacancy_id, c.name, c.email, c.phone, c.origin, c.stage, c.employee_id, c.created_at, c.stage_at, (select count(*) from document x where x.candidate_id = c.id) as documents"
            + " from candidate c join vacancy v on v.id = c.vacancy_id";

    ////////////////////////////////////////////////////////////// vagas

    @GetMapping("/api/vacancies")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE')")
    @Transactional(readOnly = true)
    public List<Vacancy> list(@RequestParam(defaultValue = "false") boolean closed) {
        return db.sql(VACANCY + " where (v.status in ('FILLED', 'CANCELLED')) = :closed" + scope() + " order by v.status, " + (closed ? "v.closed_on desc nulls last" : "v.target_on nulls last, v.opened_on") + ", v.id limit 500")
                .params(params()).param("closed", closed).query(Vacancy.class).list();
    }

    @GetMapping("/api/vacancies/{id}")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE')")
    @Transactional(readOnly = true)
    public VacancyDetail get(@PathVariable UUID id) {
        return new VacancyDetail(vacancy(id), db.sql(CANDIDATE + " where c.vacancy_id = :id order by c.stage_at desc, c.id limit 1000").param("id", id).query(Candidate.class).list());
    }

    @PostMapping("/api/vacancies")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(@Valid @RequestBody VacancyInput body) {
        return new Created(save("""
                insert into vacancy (tenant_id, title, description, department_id, unit_id, job_position_id, openings, owner_id, status, opened_on, target_on, closed_on, created_by)
                values (ctx_tenant(), :title, :description, :department, :unit, :position, :openings, :owner, :status, coalesce(cast(:opened as date), brazil_today()), :target,
                        case when :closed then brazil_today() end, ctx_user()) returning id""", null, body));
    }

    @PutMapping("/api/vacancies/{id}")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable UUID id, @Valid @RequestBody VacancyInput body) {
        vacancy(id);
        save("""
                update vacancy set title = :title, description = :description, department_id = :department, unit_id = :unit, job_position_id = :position, openings = :openings, owner_id = :owner,
                    status = :status, opened_on = coalesce(cast(:opened as date), opened_on), target_on = :target, closed_on = case when :closed then coalesce(closed_on, brazil_today()) end
                where id = :id returning id""", id, body);
    }

    private UUID save(String sql, UUID id, VacancyInput v) {
        if (v.openedOn() != null && v.targetOn() != null && v.targetOn().isBefore(v.openedOn())) throw ApiException.invalid("O prazo não pode ser antes da abertura.");
        assertExists("department", v.departmentId());
        assertExists("unit", v.unitId());
        assertExists("job_position", v.positionId());
        if (v.ownerId() != null && !db.sql("select exists (select 1 from membership where user_id = :id and status <> 'DISABLED')").param("id", v.ownerId()).query(Boolean.class).single())
            throw ApiException.invalid("Escolha uma pessoa com acesso à empresa.");
        UUID saved = db.sql(sql).param("id", id, java.sql.Types.OTHER).param("title", v.title().strip()).param("description", v.description() == null ? "" : v.description().strip())
                .param("department", v.departmentId(), java.sql.Types.OTHER).param("unit", v.unitId(), java.sql.Types.OTHER).param("position", v.positionId(), java.sql.Types.OTHER)
                .param("openings", v.openings()).param("owner", v.ownerId(), java.sql.Types.OTHER).param("status", v.status().name())
                .param("opened", v.openedOn() == null ? null : v.openedOn().toString()).param("target", v.targetOn(), java.sql.Types.DATE)
                .param("closed", v.status() == VacancyStatus.FILLED || v.status() == VacancyStatus.CANCELLED).query(UUID.class).single();
        if (db.sql("select 1 from vacancy v where v.id = :id" + scope()).params(params()).param("id", saved).query(Integer.class).optional().isEmpty())
            throw ApiException.forbidden("O seu acesso é restrito; a vaga precisa ficar em um dos seus departamentos e unidades.");
        audit.record("VACANCY_SAVED", "VACANCY", saved, Map.of("title", v.title().strip(), "status", v.status()));
        return saved;
    }

    private void assertExists(String table, UUID id) {
        if (id != null && !db.sql("select exists (select 1 from " + table + " where id = :id)").param("id", id).query(Boolean.class).single()) throw ApiException.invalid("Escolha um item da estrutura que exista.");
    }

    private Vacancy vacancy(UUID id) {
        return db.sql(VACANCY + " where v.id = :id" + scope()).params(params()).param("id", id).query(Vacancy.class).optional().orElseThrow(ApiException::notFound);
    }

    @GetMapping("/api/vacancies/summary")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE')")
    @Transactional(readOnly = true)
    public Summary summary() {
        var origins = db.sql("select coalesce(nullif(c.origin, ''), 'Não informada') as name, count(*) as candidates, count(*) filter (where c.stage = 'HIRED' and joined(c.employee_id)) as hired from candidate c join vacancy v on v.id = c.vacancy_id"
                + " where c.created_at > now() - interval '12 months'" + scope() + " group by 1 order by candidates desc, 1 limit 12").params(params()).query(Origin.class).list();
        return db.sql("select count(*) filter (where v.status = 'OPEN') as open, coalesce(sum(greatest(v.openings - c.hired, 0)) filter (where v.status = 'OPEN'), 0) as remaining,"
                + " count(*) filter (where v.status = 'OPEN' and v.target_on < brazil_today()) as late, coalesce(sum(c.in_progress) filter (where v.status in ('OPEN', 'PAUSED')), 0) as in_progress,"
                + " coalesce(sum(c.recent), 0) as hired, sum(c.days)::float8 / nullif(sum(c.recent), 0) as average_days from vacancy v"
                + " cross join lateral (select count(*) filter (where stage = 'HIRED' and joined(employee_id)) as hired, count(*) filter (where stage in ('NEW', 'SCREENING', 'INTERVIEW', 'OFFER')) as in_progress,"
                + " count(*) filter (where stage = 'HIRED' and joined(employee_id) and stage_at > now() - interval '12 months') as recent,"
                + " sum((stage_at at time zone 'America/Sao_Paulo')::date - v.opened_on) filter (where stage = 'HIRED' and joined(employee_id) and stage_at > now() - interval '12 months') as days"
                + " from candidate where vacancy_id = v.id) c where true" + scope()).params(params())
                .query((rs, i) -> new Summary(rs.getLong("open"), rs.getLong("remaining"), rs.getLong("late"), rs.getLong("in_progress"), rs.getLong("hired"),
                        rs.getObject("average_days", Double.class), origins)).single();
    }

    ////////////////////////////////////////////////////////////// candidatos

    @GetMapping("/api/candidates/{id}")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE')")
    @Transactional(readOnly = true)
    public CandidateDetail candidate(@PathVariable UUID id) {
        var c = find(id);
        return new CandidateDetail(c, vacancy(c.vacancyId()), db.sql("select e.kind, e.body, coalesce(m.display_name, 'Sistema') as actor, e.created_at from candidate_event e left join membership m on m.user_id = e.actor_id"
                + " where e.candidate_id = :id order by e.id").param("id", id).query(Event.class).list());
    }

    @PostMapping("/api/vacancies/{id}/candidates")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created add(@PathVariable UUID id, @Valid @RequestBody CandidateInput body) {
        var status = vacancy(id).status();
        if (status == VacancyStatus.FILLED || status == VacancyStatus.CANCELLED) throw ApiException.conflict("A vaga já foi encerrada. Reabra-a para receber candidatos.");
        UUID candidate = write("insert into candidate (tenant_id, vacancy_id, name, email, phone, origin, created_by) values (ctx_tenant(), :id, :name, :email, :phone, :origin, ctx_user()) returning id", id, body);
        event(candidate, "CREATED", "");
        audit.record("CANDIDATE_ADDED", "CANDIDATE", candidate, Map.of("vacancy", vacancy(id).title()));
        return new Created(candidate);
    }

    @PutMapping("/api/candidates/{id}")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void edit(@PathVariable UUID id, @Valid @RequestBody CandidateInput body) {
        find(id);
        write("update candidate set name = :name, email = :email, phone = :phone, origin = :origin where id = :id returning id", id, body);
        audit.record("CANDIDATE_CHANGED", "CANDIDATE", id, Map.of());
    }

    private UUID write(String sql, UUID id, CandidateInput c) {
        try {
            return db.sql(sql).param("id", id).param("name", c.name().strip()).param("email", blank(c.email())).param("phone", blank(c.phone())).param("origin", c.origin() == null ? "" : c.origin().strip()).query(UUID.class).single();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("Já existe um candidato com este e-mail nesta vaga.");
        }
    }

    @PostMapping("/api/candidates/{id}/stage")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void move(@PathVariable UUID id, @Valid @RequestBody Move body) {
        var c = lock(id);
        if (body.stage() == Stage.HIRED) throw ApiException.invalid("Use Contratar, que cria o cadastro da pessoa.");
        if (c.stage() == Stage.HIRED) throw ApiException.conflict("Esta pessoa já foi contratada.");
        if (c.stage() != body.stage()) stage(id, body.stage());
        if (body.note() != null && !body.note().isBlank()) event(id, "COMMENT", body.note().strip());
    }

    @PostMapping("/api/candidates/{id}/comments")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void comment(@PathVariable UUID id, @Valid @RequestBody Note body) {
        find(id);
        event(id, "COMMENT", body.body().strip());
    }

    /** O cadastro nasce pelo mesmo caminho do formulário de Pessoas: mesmas regras, mesma conferência de nome repetido. */
    @PostMapping("/api/candidates/{id}/hire")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE') and hasAuthority('PEOPLE_EDIT')")
    public Hired hire(@PathVariable UUID id, @Valid @RequestBody Hire body) {
        var c = lock(id);
        if (c.stage() == Stage.HIRED) throw ApiException.conflict("Esta pessoa já foi contratada.");
        var v = vacancy(c.vacancyId());
        if (v.status() == VacancyStatus.FILLED || v.status() == VacancyStatus.CANCELLED) throw ApiException.conflict("A vaga já foi encerrada. Reabra-a para contratar.");
        if (body.hiredOn().isAfter(LocalDate.now(BRAZIL).plusYears(1))) throw ApiException.invalid("A admissão está a mais de um ano. Confira o ano.");
        var values = new EnumMap<EmployeeField, String>(EmployeeField.class);
        if (body.employeeId() == null) values.put(EmployeeField.FULL_NAME, c.name());
        values.put(EmployeeField.HIRED_ON, body.hiredOn().toString());
        if (c.phone() != null) values.put(EmployeeField.PHONE, c.phone());
        if (v.departmentId() != null) values.put(EmployeeField.DEPARTMENT, v.departmentId().toString());
        if (v.unitId() != null) values.put(EmployeeField.UNIT, v.unitId().toString());
        if (v.positionId() != null) values.put(EmployeeField.POSITION, v.positionId().toString());
        UUID manual = db.sql("select id from data_source where builtin").query(UUID.class).single();
        UUID employee = body.employeeId() == null ? people.create(new PeopleController.NewPerson(manual, null, values, body.sameName())).id() : rehire(body.employeeId(), manual, values, body.hiredOn());
        db.sql("update candidate set employee_id = :employee where id = :id").param("employee", employee).param("id", id).update();
        db.sql("update document set employee_id = :employee where candidate_id = :id").param("employee", employee).param("id", id).update();
        stage(id, Stage.HIRED);
        if (v.hired() + 1 >= v.openings()) {
            db.sql("update vacancy set status = 'FILLED', closed_on = brazil_today() where id = :id").param("id", v.id()).update();
            audit.record("VACANCY_SAVED", "VACANCY", v.id(), Map.of("title", v.title(), "status", VacancyStatus.FILLED));
        }
        audit.record("CANDIDATE_HIRED", "PERSON", employee, Map.of("vacancy", v.title()));
        UUID process = null;
        if (body.templateId() != null) {
            if (!Actor.require().can(Permission.TASKS_MANAGE)) throw ApiException.forbidden("Só quem gerencia processos pode iniciar a admissão.");
            process = processes.start(new ProcessController.Start(body.templateId(), null, employee, null, null, body.fields() == null ? Map.of() : body.fields(), false)).id();
        }
        return new Hired(employee, process);
    }

    /** Quem já trabalhou aqui volta para o mesmo cadastro; o vínculo anterior fica no histórico. */
    private UUID rehire(UUID person, UUID source, Map<EmployeeField, String> values, LocalDate hiredOn) {
        record Past(String situation, LocalDate last) {}
        var past = db.sql("select " + PeopleFilter.SITUATION + " as situation, e.terminated_on as last from employee e where e.id = :id and e.anonymized_at is null" + PeopleFilter.scope())
                .params(PeopleFilter.scopeParams()).param("id", person).query(Past.class).optional().orElseThrow(() -> ApiException.invalid("Escolha um cadastro que exista."));
        if (!past.situation().equals("TERMINATED") && !past.situation().equals("WITHDRAWN")) throw ApiException.conflict("Esta pessoa ainda está no quadro ou com admissão prevista.");
        if (past.last() != null && !hiredOn.isAfter(past.last())) throw ApiException.invalid("A nova admissão precisa ser depois do último desligamento.");
        values.put(EmployeeField.STATUS, "ACTIVE");
        people.update(person, new PeopleController.Values(source, values, null));
        if (!db.sql("select " + PeopleFilter.SITUATION + " in ('ACTIVE', 'ON_LEAVE', 'UPCOMING') from employee e where e.id = :id").param("id", person).query(Boolean.class).single())
            throw ApiException.conflict("Outra fonte ainda informa que esta pessoa saiu e vale mais que o cadastro manual. Atualize a fonte ou resolva a divergência em Pessoas.");
        return person;
    }

    /** A pessoa contratada não chegou a entrar. O cadastro fica como não admitido e a posição volta a ficar aberta. */
    @PostMapping("/api/candidates/{id}/undo-hire")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE') and hasAuthority('PEOPLE_EDIT')")
    public Undone undoHire(@PathVariable UUID id) {
        var c = lock(id);
        if (c.stage() != Stage.HIRED || c.employeeId() == null) throw ApiException.conflict("Esta pessoa não está como contratada.");
        String situation = db.sql("select " + PeopleFilter.SITUATION + " from employee e where e.id = :id").param("id", c.employeeId()).query(String.class).single();
        if (!situation.equals("UPCOMING") && !situation.equals("WITHDRAWN")) throw ApiException.conflict("A pessoa já entrou na empresa. Registre o desligamento em Pessoas.");
        boolean returning = db.sql("select exists (select 1 from employee_period where employee_id = :id)").param("id", c.employeeId()).query(Boolean.class).single();
        if (returning) throw ApiException.conflict("Esta pessoa já trabalhou aqui antes, então o cadastro dela não pode virar “não admitido”. Corrija a admissão em Pessoas.");
        if (situation.equals("UPCOMING")) {
            UUID manual = db.sql("select id from data_source where builtin").query(UUID.class).single();
            people.update(c.employeeId(), new PeopleController.Values(manual, Map.of(EmployeeField.STATUS, "WITHDRAWN"), null));
        }
        stage(id, Stage.WITHDRAWN);
        var v = vacancy(c.vacancyId());
        if (v.status() == VacancyStatus.FILLED) {
            db.sql("update vacancy set status = 'OPEN', closed_on = null where id = :id").param("id", v.id()).update();
            audit.record("VACANCY_SAVED", "VACANCY", v.id(), Map.of("title", v.title(), "status", VacancyStatus.OPEN));
        }
        audit.record("HIRE_UNDONE", "PERSON", c.employeeId(), Map.of("vacancy", v.title()));
        var open = db.sql("select id from process where employee_id = :id and status = 'OPEN'").param("id", c.employeeId()).query(UUID.class).list();
        if (!Actor.require().can(Permission.TASKS_MANAGE)) return new Undone(open.size());
        open.forEach(processes::cancel);
        return new Undone(0);
    }

    @DeleteMapping("/api/candidates/{id}")
    @PreAuthorize("hasAuthority('RECRUITING_MANAGE') and hasAuthority('RECRUITING_DELETE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        var c = lock(id);
        db.sql("select erase_candidate(:id)").param("id", id).query().listOfRows();
        audit.record("CANDIDATE_DELETED", "CANDIDATE", id, Map.of("vacancy", vacancy(c.vacancyId()).title()));
    }

    private void stage(UUID id, Stage stage) {
        db.sql("update candidate set stage = :stage, stage_at = now() where id = :id").param("stage", stage.name()).param("id", id).update();
        event(id, "STAGE", stage.label);
    }

    private void event(UUID candidate, String kind, String body) {
        db.sql("insert into candidate_event (tenant_id, candidate_id, actor_id, kind, body) values (ctx_tenant(), :id, ctx_user(), :kind, :body)").param("id", candidate).param("kind", kind).param("body", body).update();
    }

    private Candidate find(UUID id) {
        return db.sql(CANDIDATE + " where c.id = :id" + scope()).params(params()).param("id", id).query(Candidate.class).optional().orElseThrow(ApiException::notFound);
    }

    /** Duas contratações na mesma vaga acontecem uma de cada vez, para a contagem de posições ficar certa. */
    private Candidate lock(UUID id) {
        var c = find(id);
        db.sql("select id from vacancy where id = :id for update").param("id", c.vacancyId()).query(UUID.class).single();
        return find(id);
    }

    private static String blank(String text) { return text == null || text.isBlank() ? null : text.strip(); }
}
