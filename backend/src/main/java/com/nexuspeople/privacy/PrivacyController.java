package com.nexuspeople.privacy;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.datahub.EmployeeField;
import com.nexuspeople.datahub.EmployeeHub;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Direitos dos titulares e fim do prazo de guarda. Nada é apagado sozinho: a plataforma mostra a lista e uma pessoa confirma. */
@RestController
@RequestMapping("/api/privacy")
@Transactional
public class PrivacyController {
    /** Prazo do art. 19, II, da LGPD para a declaração completa. */
    static final int ANSWER_DAYS = 15;

    enum Kind { CONFIRMATION, ACCESS, CORRECTION, DELETION, PORTABILITY, SHARING, OBJECTION }
    enum Status { OPEN, DONE, REFUSED }

    /** @param expiresOn quando terminou o prazo de guarda */
    record Expired(UUID id, String name, LocalDate endedOn, LocalDate expiresOn) {}
    record Retention(List<Expired> people, long totalPeople, List<Expired> candidates, long totalCandidates) {}
    record Request(UUID id, Kind kind, UUID employeeId, String employee, String requester, String description, LocalDate receivedOn, LocalDate dueOn, Status status, String answer, String author) {}
    record RequestInput(@NotNull(message = "Escolha o tipo de pedido.") Kind kind, UUID employeeId, @Size(max = 200) String requester, @Size(max = 5000) String description, LocalDate receivedOn,
                        @NotNull Status status, @Size(max = 5000) String answer) {}
    record Ids(@NotEmpty(message = "Escolha ao menos uma pessoa.") @Size(max = 200) List<@NotNull UUID> ids) {}
    record Created(UUID id) {}

    private final JdbcClient db;
    private final EmployeeHub hub;
    private final Audit audit;

    PrivacyController(JdbcClient db, EmployeeHub hub, Audit audit) {
        this.db = db;
        this.hub = hub;
        this.audit = audit;
    }

    /** Pedidos e prazos valem para a empresa toda, então o acesso restrito a departamentos ou unidades não serve. */
    private static void assertWholeCompany() {
        var me = Actor.require();
        if (!me.departmentIds().isEmpty() || !me.unitIds().isEmpty()) throw ApiException.forbidden("Só quem vê a empresa toda pode cuidar da privacidade.");
    }

    ////////////////////////////////////////////////////////////// pedidos dos titulares

    @GetMapping("/requests")
    @PreAuthorize("hasAuthority('PRIVACY_MANAGE')")
    @Transactional(readOnly = true)
    public List<Request> requests() {
        assertWholeCompany();
        return db.sql("select r.id, r.kind, r.employee_id, e.full_name as employee, r.requester, r.description, r.received_on, r.due_on, r.status, r.answer, m.display_name as author from privacy_request r"
                + " left join employee e on e.id = r.employee_id left join membership m on m.user_id = r.created_by order by r.status <> 'OPEN', case when r.status = 'OPEN' then r.due_on end, r.received_on desc, r.id limit 500")
                .query(Request.class).list();
    }

    @PostMapping("/requests")
    @PreAuthorize("hasAuthority('PRIVACY_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created add(@Valid @RequestBody RequestInput body) {
        return new Created(save("""
                insert into privacy_request (tenant_id, kind, employee_id, requester, description, received_on, due_on, status, answer, answered_at, created_by)
                values (ctx_tenant(), :kind, :employee, :requester, :description, coalesce(cast(:received as date), brazil_today()), coalesce(cast(:received as date), brazil_today()) + :days, :status, :answer,
                        case when :status <> 'OPEN' then now() end, ctx_user()) returning id""", null, body));
    }

    @PutMapping("/requests/{id}")
    @PreAuthorize("hasAuthority('PRIVACY_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void change(@PathVariable UUID id, @Valid @RequestBody RequestInput body) {
        save("""
                update privacy_request set kind = :kind, employee_id = :employee, requester = :requester, description = :description, received_on = coalesce(cast(:received as date), received_on),
                    due_on = coalesce(cast(:received as date), received_on) + :days, status = :status, answer = :answer, answered_at = case when :status <> 'OPEN' then coalesce(answered_at, now()) end
                where id = :id returning id""", id, body);
    }

    private UUID save(String sql, UUID id, RequestInput r) {
        assertWholeCompany();
        String requester = text(r.requester()), answer = text(r.answer());
        if (r.employeeId() == null && requester.isEmpty()) throw ApiException.invalid("Diga quem fez o pedido.");
        if (r.employeeId() != null) assertPerson(r.employeeId());
        if (r.status() != Status.OPEN && answer.isEmpty()) throw ApiException.invalid("Registre o que foi respondido.");
        if (r.receivedOn() != null && r.receivedOn().isAfter(LocalDate.now(java.time.ZoneId.of("America/Sao_Paulo")))) throw ApiException.invalid("O recebimento não pode ser no futuro.");
        UUID saved = db.sql(sql).param("id", id, java.sql.Types.OTHER).param("kind", r.kind().name()).param("employee", r.employeeId(), java.sql.Types.OTHER)
                .param("requester", r.employeeId() == null ? requester : "").param("description", text(r.description())).param("received", r.receivedOn() == null ? null : r.receivedOn().toString())
                .param("days", ANSWER_DAYS).param("status", r.status().name()).param("answer", answer).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        audit.record("PRIVACY_REQUEST_SAVED", "PRIVACY_REQUEST", saved, Map.of("status", r.status()));
        return saved;
    }

    /** Tudo o que a plataforma guarda sobre a pessoa, para responder a um pedido de acesso ou portabilidade. */
    @PostMapping("/people/{id}/export")
    @PreAuthorize("hasAuthority('PRIVACY_MANAGE') and hasAuthority('PEOPLE_VIEW') and hasAuthority('PEOPLE_SENSITIVE')")
    public Map<String, Object> export(@PathVariable UUID id) {
        assertWholeCompany();
        assertPerson(id);
        var names = new LinkedHashMap<String, String>();
        db.sql("select id::text, name from department union all select id::text, name from unit union all select id::text, name from job_position union all select id::text, name from cost_center")
                .query(rs -> { names.put(rs.getString(1), rs.getString(2)); });
        var data = new ArrayList<Map<String, Object>>();
        db.sql("select c.field, c.value, c.selected, c.received_at::text as received, s.name as source from employee_claim c join data_source s on s.id = c.source_id where c.employee_id = :id order by c.field, s.name")
                .param("id", id).query(rs -> {
            var field = EmployeeField.valueOf(rs.getString("field"));
            String value = hub.open(id, field, rs.getString("value"));
            data.add(row("campo", field.label, "valor", field.type == EmployeeField.Type.REFERENCE ? names.getOrDefault(value, value) : value, "fonte", rs.getString("source"),
                    "em uso", rs.getBoolean("selected"), "recebido em", rs.getString("received")));
        });
        var changes = new ArrayList<Map<String, Object>>();
        db.sql("select h.field, h.value, h.kind, h.at::text as at, s.name as source from employee_change h join data_source s on s.id = h.source_id where h.employee_id = :id order by h.id").param("id", id).query(rs -> {
            var field = EmployeeField.valueOf(rs.getString("field"));
            String value = rs.getString("value");
            changes.add(row("quando", rs.getString("at"), "campo", field.label, "valor", value == null ? null : field.type == EmployeeField.Type.REFERENCE ? names.getOrDefault(value, value) : hub.open(id, field, value),
                    "tipo", switch (rs.getString("kind")) { case "REMOVED" -> "retirado"; case "RESOLVED" -> "escolhido"; default -> "informado"; }, "fonte", rs.getString("source")));
        });
        var result = row("gerado em", java.time.OffsetDateTime.now().toString(), "dados", data, "histórico", changes,
                "matrículas", list("select s.name as fonte, x.external_id as matrícula from employee_external_id x join data_source s on s.id = x.source_id where x.employee_id = :id order by 1, 2", id),
                "vínculos anteriores", list("select hired_on::text as admissão, terminated_on::text as desligamento from employee_period where employee_id = :id order by 1", id),
                "documentos", list("select c.name as categoria, d.title as título, (select string_agg(v.file_name, ', ' order by v.number) from document_version v where v.document_id = d.id) as arquivos, d.external_url as endereço, d.created_at::text as \"incluído em\", d.expires_on::text as validade from document d join document_category c on c.id = d.category_id where d.employee_id = :id order by d.created_at", id),
                "processos", list("select name as processo, started_at::text as \"iniciado em\", finished_at::text as \"encerrado em\", fields::text as informações, (select string_agg(c.body, E'\\n' order by c.id) from process_comment c where c.process_id = process.id) as conversa from process where employee_id = :id order by started_at", id),
                "tarefas", list("select title as tarefa, description as descrição, (select string_agg(i ->> 'text', E'\\n') from jsonb_array_elements(items) i) as \"lista de itens\", (select string_agg(v.body, E'\\n' order by v.id) from task_event v where v.task_id = task.id and v.kind in ('COMMENT', 'APPROVED', 'REJECTED') and v.body <> '') as conversa, created_at::text as \"criada em\", finished_at::text as \"concluída em\" from task where employee_id = :id order by created_at", id),
                "candidaturas", list("select v.title as vaga, k.created_at::text as \"recebida em\", k.email, k.phone as telefone, k.origin as origem, (select string_agg(v.body, E'\\n' order by v.id) from candidate_event v where v.candidate_id = k.id and v.kind in ('COMMENT', 'STAGE')) as andamento from candidate k join vacancy v on v.id = k.vacancy_id where k.employee_id = :id order by k.created_at", id),
                "pedidos de privacidade", list("select kind as tipo, received_on::text as \"recebido em\", description as detalhes, answer as resposta from privacy_request where employee_id = :id order by received_on", id),
                "consultas a dados sensíveis e documentos", list("select at::text as quando, actor_name as quem, case action when 'SENSITIVE_VIEWED' then 'Viu dados sensíveis' when 'DOCUMENT_DOWNLOADED' then 'Baixou documento' else 'Gerou este relatório' end as \"o que\""
                        + " from audit_log where entity_id = :id and action in ('SENSITIVE_VIEWED', 'DOCUMENT_DOWNLOADED', 'PERSON_EXPORTED') order by id", id));
        audit.record("PERSON_EXPORTED", "PERSON", id, Map.of());
        return result;
    }

    record CandidateFound(UUID id, String name, String vacancy, LocalDate receivedOn) {}

    /** Quem se candidatou e não foi contratado também é titular dos dados. */
    @GetMapping("/candidates")
    @PreAuthorize("hasAuthority('PRIVACY_MANAGE')")
    @Transactional(readOnly = true)
    public List<CandidateFound> candidates(@RequestParam @Size(min = 2, max = 200) String q) {
        assertWholeCompany();
        return db.sql("select k.id, k.name, v.title as vacancy, (k.created_at at time zone 'America/Sao_Paulo')::date as received_on from candidate k join vacancy v on v.id = k.vacancy_id where k.employee_id is null"
                + " and (strpos(search_key(k.name), search_key(:q)) > 0 or lower(k.email) = lower(:q)) order by lower(k.name), k.created_at limit 10").param("q", q.strip()).query(CandidateFound.class).list();
    }

    @PostMapping("/candidates/{id}/export")
    @PreAuthorize("hasAuthority('PRIVACY_MANAGE')")
    public Map<String, Object> exportCandidate(@PathVariable UUID id) {
        assertWholeCompany();
        var data = list("select k.name as nome, k.email, k.phone as telefone, k.origin as origem, v.title as vaga, k.created_at::text as \"recebido em\" from candidate k join vacancy v on v.id = k.vacancy_id where k.id = :id", id);
        if (data.isEmpty()) throw ApiException.notFound();
        var result = row("gerado em", java.time.OffsetDateTime.now().toString(), "dados", data,
                "andamento", list("select e.created_at::text as quando, case e.kind when 'CREATED' then 'Candidato adicionado' when 'STAGE' then 'Passou para ' || e.body else e.body end as registro from candidate_event e where e.candidate_id = :id order by e.id", id),
                "documentos", list("select c.name as categoria, d.title as título, (select string_agg(v.file_name, ', ' order by v.number) from document_version v where v.document_id = d.id) as arquivos, d.created_at::text as \"incluído em\" from document d join document_category c on c.id = d.category_id where d.candidate_id = :id order by d.created_at", id));
        audit.record("CANDIDATE_EXPORTED", "CANDIDATE", id, Map.of());
        return result;
    }

    private List<Map<String, Object>> list(String sql, UUID id) { return db.sql(sql).param("id", id).query().listOfRows(); }

    private static Map<String, Object> row(Object... pairs) {
        var row = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) row.put((String) pairs[i], pairs[i + 1]);
        return row;
    }

    ////////////////////////////////////////////////////////////// fim do prazo de guarda

    @GetMapping("/retention")
    @PreAuthorize("hasAuthority('PRIVACY_MANAGE')")
    @Transactional(readOnly = true)
    public Retention retention() {
        assertWholeCompany();
        return new Retention(
                db.sql("select e.id, e.full_name as name, r.ended_on, r.expires_on from employee_retention r join employee e on e.id = r.employee_id where r.expires_on <= brazil_today() order by r.expires_on, e.id limit 200")
                        .query(Expired.class).list(),
                db.sql("select count(*) from employee_retention where expires_on <= brazil_today()").query(Long.class).single(),
                db.sql(CANDIDATES + " order by 4, 1 limit 200").query(Expired.class).list(),
                db.sql("select count(*) from (" + CANDIDATES + ") x").query(Long.class).single());
    }

    /** Quem não foi contratado: conta do fim da participação, ou do fechamento da vaga para quem ficou no meio do caminho. */
    private static final String CANDIDATES = """
            select x.id, x.name, x.ended_on, x.expires_on from (
              select c.id, c.name, o.day as ended_on, (o.day + make_interval(months => s.retention_candidate_months))::date as expires_on
              from candidate c join vacancy v on v.id = c.vacancy_id join company_setting s on s.tenant_id = c.tenant_id
              cross join lateral (select case when c.stage in ('REJECTED', 'WITHDRAWN') then (c.stage_at at time zone 'America/Sao_Paulo')::date
                                              when c.stage <> 'HIRED' and v.status in ('FILLED', 'CANCELLED') then v.closed_on end as day) o
              where c.employee_id is null) x
            where x.expires_on <= brazil_today()""";

    /** Não tem volta. Só vale para quem está na lista de prazo encerrado; o banco confere de novo. */
    @PostMapping("/people/anonymize")
    @PreAuthorize("hasAuthority('PRIVACY_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void anonymize(@Valid @RequestBody Ids body) {
        assertWholeCompany();
        var ids = body.ids().stream().distinct().sorted().toList();
        if (db.sql("select count(*) from employee_retention where employee_id = any(:ids) and expires_on <= brazil_today()").param("ids", ids.toArray(UUID[]::new)).query(Long.class).single() != ids.size())
            throw ApiException.conflict("Alguém desta lista ainda está no prazo de guarda. Atualize a página e confira.");
        if (db.sql("select exists (select 1 from privacy_request where employee_id = any(:ids) and status = 'OPEN')").param("ids", ids.toArray(UUID[]::new)).query(Boolean.class).single())
            throw ApiException.conflict("Há um pedido de titular em aberto de alguém desta lista. Responda ao pedido antes: depois não haverá mais o que entregar.");
        hub.anonymize(ids);
        for (var id : ids) audit.record("PERSON_ANONYMIZED", "PERSON", id, Map.of());
    }

    @PostMapping("/candidates/delete")
    @PreAuthorize("hasAuthority('PRIVACY_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteCandidates(@Valid @RequestBody Ids body) {
        assertWholeCompany();
        var ids = body.ids().stream().distinct().toList();
        if (db.sql("select count(*) from (" + CANDIDATES + ") x where id = any(:ids)").param("ids", ids.toArray(UUID[]::new)).query(Long.class).single() != ids.size())
            throw ApiException.conflict("Alguém desta lista ainda está no prazo de guarda. Atualize a página e confira.");
        for (var id : ids) {
            db.sql("select erase_candidate(:id)").param("id", id).query().listOfRows();
            audit.record("CANDIDATE_DELETED", "CANDIDATE", id, Map.of());
        }
    }

    private void assertPerson(UUID id) {
        if (db.sql("select 1 from employee e where e.id = :id" + PeopleFilter.scope()).params(PeopleFilter.scopeParams()).param("id", id).query(Integer.class).optional().isEmpty()) throw ApiException.notFound();
    }

    private static String text(String value) { return value == null ? "" : value.strip(); }
}
