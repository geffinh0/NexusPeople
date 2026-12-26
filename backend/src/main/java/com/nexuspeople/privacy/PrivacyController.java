package com.nexuspeople.privacy;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.datahub.AbsenceController;
import com.nexuspeople.datahub.EmployeeField;
import com.nexuspeople.datahub.EmployeeHub;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.operations.Notifications;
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

    /** @param waiting já está em um pedido de eliminação à espera de confirmação */
    record Expired(UUID id, String name, LocalDate endedOn, LocalDate expiresOn, boolean waiting) {}
    enum Subject { PEOPLE, CANDIDATES }
    /** @param names só enquanto o pedido espera: depois, não há mais nome a mostrar */
    record Erasure(UUID id, Subject kind, int count, List<String> names, Status status, String note, String requester, java.time.OffsetDateTime requestedAt, String decider, java.time.OffsetDateTime decidedAt, boolean own) {}
    record Decision(boolean approved, @Size(max = 1000) String note) {}
    /** @param waiting falta outra pessoa confirmar */
    record Asked(boolean waiting) {}
    record Retention(List<Expired> people, long totalPeople, List<Expired> candidates, long totalCandidates) {}
    record Request(UUID id, Kind kind, UUID employeeId, String employee, String requester, String description, LocalDate receivedOn, LocalDate dueOn, Status status, String answer, String author) {}
    record RequestInput(@NotNull(message = "Escolha o tipo de pedido.") Kind kind, UUID employeeId, @Size(max = 200) String requester, @Size(max = 5000) String description, LocalDate receivedOn,
                        @NotNull Status status, @Size(max = 5000) String answer) {}
    record Ids(@NotEmpty(message = "Escolha ao menos uma pessoa.") @Size(max = 200) List<@NotNull UUID> ids) {}
    record Created(UUID id) {}

    private final JdbcClient db;
    private final EmployeeHub hub;
    private final AbsenceController absences;
    private final Audit audit;
    private final Notifications notifications;

    PrivacyController(JdbcClient db, EmployeeHub hub, AbsenceController absences, Audit audit, Notifications notifications) {
        this.absences = absences;
        this.db = db;
        this.hub = hub;
        this.audit = audit;
        this.notifications = notifications;
    }

    /** Pedidos e prazos valem para a empresa toda, então o acesso restrito a departamentos ou unidades não serve. */
    private static void assertWholeCompany() {
        var me = Actor.require();
        if (!me.departmentIds().isEmpty() || !me.unitIds().isEmpty()) throw ApiException.forbidden("Só quem vê a empresa toda pode cuidar da privacidade.");
    }

    ////////////////////////////////////////////////////////////// pedidos dos titulares

    @GetMapping("/requests")
    @PreAuthorize("hasAuthority('PRIVACY_VIEW')")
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
                "férias", list("select number as período, starts_on::text as início, days as dias, sold_days as \"dias vendidos\" from vacation where employee_id = :id order by starts_on", id),
                "afastamentos", absences.exportLeaves(id),
                "documentos", list("select c.name as categoria, d.title as título, (select string_agg(v.file_name, ', ' order by v.number) from document_version v where v.document_id = d.id) as arquivos, d.external_url as endereço, d.created_at::text as \"incluído em\", d.expires_on::text as validade from document d join document_category c on c.id = d.category_id where d.employee_id = :id order by d.created_at", id),
                "processos", list("select name as processo, started_at::text as \"iniciado em\", finished_at::text as \"encerrado em\", fields::text as informações, (select string_agg(c.body, E'\\n' order by c.id) from process_comment c where c.process_id = process.id) as conversa from process where employee_id = :id order by started_at", id),
                "tarefas", list("select title as tarefa, description as descrição, (select string_agg(i ->> 'text', E'\\n') from jsonb_array_elements(items) i) as \"lista de itens\", (select string_agg(v.body, E'\\n' order by v.id) from task_event v where v.task_id = task.id and v.kind in ('COMMENT', 'APPROVED', 'REJECTED') and v.body <> '') as conversa, created_at::text as \"criada em\", finished_at::text as \"concluída em\" from task where employee_id = :id order by created_at", id),
                "candidaturas", list("select v.title as vaga, k.created_at::text as \"recebida em\", k.email, k.phone as telefone, k.origin as origem, (select string_agg(concat_ws(': ', v.subject, v.body), E'\\n' order by v.id) from candidate_event v where v.candidate_id = k.id and v.kind <> 'CREATED') as andamento from candidate k join vacancy v on v.id = k.vacancy_id where k.employee_id = :id order by k.created_at", id),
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
                "andamento", list("select e.created_at::text as quando, case e.kind when 'CREATED' then 'Candidato adicionado' when 'STAGE' then 'Passou para ' || e.body when 'OPINION' then case e.verdict when 'YES' then 'Parecer favorável: ' when 'NO' then 'Parecer contrário: ' else 'Parecer em dúvida: ' end || e.body else concat_ws(': ', e.subject, e.body) end as registro from candidate_event e where e.candidate_id = :id order by e.id", id),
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
    @PreAuthorize("hasAuthority('PRIVACY_VIEW')")
    @Transactional(readOnly = true)
    public Retention retention() {
        assertWholeCompany();
        return new Retention(
                db.sql("select e.id, e.full_name as name, r.ended_on, r.expires_on, " + WAITING.formatted("e.id") + " from employee_retention r join employee e on e.id = r.employee_id where r.expires_on <= brazil_today() order by r.expires_on, e.id limit 200")
                        .query(Expired.class).list(),
                db.sql("select count(*) from employee_retention where expires_on <= brazil_today()").query(Long.class).single(),
                db.sql("select x.*, " + WAITING.formatted("x.id") + " from (" + CANDIDATES + ") x order by 4, 1 limit 200").query(Expired.class).list(),
                db.sql("select count(*) from (" + CANDIDATES + ") x").query(Long.class).single());
    }

    private static final String WAITING = "exists (select 1 from erasure_request q where q.status = 'OPEN' and %s = any(q.subjects)) as waiting";

    /** Quem não foi contratado: conta do fim da participação, ou do fechamento da vaga para quem ficou no meio do caminho. */
    private static final String CANDIDATES = """
            select x.id, x.name, x.ended_on, x.expires_on from (
              select c.id, c.name, o.day as ended_on, (o.day + make_interval(months => s.retention_candidate_months))::date as expires_on
              from candidate c join vacancy v on v.id = c.vacancy_id join company_setting s on s.tenant_id = c.tenant_id
              cross join lateral (select case when c.stage in ('REJECTED', 'WITHDRAWN') then (c.stage_at at time zone 'America/Sao_Paulo')::date
                                              when c.stage <> 'HIRED' and v.status in ('FILLED', 'CANCELLED') then v.closed_on end as day) o
              where c.employee_id is null) x
            where x.expires_on <= brazil_today()""";

    @PostMapping("/people/anonymize")
    @PreAuthorize("hasAuthority('PRIVACY_MANAGE')")
    public Asked anonymize(@Valid @RequestBody Ids body) { return ask(Subject.PEOPLE, body); }

    @PostMapping("/candidates/delete")
    @PreAuthorize("hasAuthority('PRIVACY_MANAGE')")
    public Asked deleteCandidates(@Valid @RequestBody Ids body) { return ask(Subject.CANDIDATES, body); }

    /** Eliminar não tem volta: por padrão, o pedido de uma pessoa só acontece quando outra confirma. */
    private Asked ask(Subject kind, Ids body) {
        assertWholeCompany();
        var ids = body.ids().stream().distinct().sorted().toArray(UUID[]::new);
        assertErasable(kind, ids);
        if (!db.sql("select confirm_erasure from company_setting for update").query(Boolean.class).single()) {
            erase(kind, ids);
            return new Asked(false);
        }
        if (db.sql("select exists (select 1 from erasure_request where status = 'OPEN' and subjects && :ids)").param("ids", ids).query(Boolean.class).single())
            throw ApiException.conflict("Alguém desta lista já espera confirmação. Atualize a página.");
        var others = db.sql("select m.user_id from membership m join role r on r.id = m.role_id where m.status = 'ACTIVE' and m.user_id <> ctx_user() and 'PRIVACY_ERASE' = any(r.permissions)"
                + " and m.department_ids = '{}' and m.unit_ids = '{}'").query(UUID.class).list();
        if (others.isEmpty()) throw ApiException.conflict("Ninguém mais pode confirmar a eliminação. Dê o perfil Encarregado de dados a outra pessoa ou desligue essa exigência em Administração → Empresa.");
        UUID id = db.sql("insert into erasure_request (tenant_id, kind, subjects, requested_by) values (ctx_tenant(), :kind, :ids, ctx_user()) returning id")
                .param("kind", kind.name()).param("ids", ids).query(UUID.class).single();
        notifications.send(others, false, Actor.require().name() + " pediu a eliminação de " + ids.length + (ids.length == 1 ? " cadastro" : " cadastros") + ": falta outra pessoa confirmar", "/administracao/privacidade");
        audit.record("ERASURE_REQUESTED", "ERASURE", id, Map.of("kind", kind, "count", ids.length));
        return new Asked(true);
    }

    @GetMapping("/erasures")
    @PreAuthorize("hasAuthority('PRIVACY_VIEW')")
    @Transactional(readOnly = true)
    public List<Erasure> erasures() {
        assertWholeCompany();
        return db.sql("""
                select q.*, a.display_name as requester, b.display_name as decider, q.requested_by = ctx_user() as own,
                       case when q.status = 'OPEN' then array(select full_name from employee where id = any(q.subjects) union all select name from candidate where id = any(q.subjects) order by 1) else '{}' end as names
                from erasure_request q left join membership a on a.user_id = q.requested_by left join membership b on b.user_id = q.decided_by
                order by q.status <> 'OPEN', q.requested_at desc limit 50""").query((rs, i) -> new Erasure(rs.getObject("id", UUID.class), Subject.valueOf(rs.getString("kind")),
                ((Object[]) rs.getArray("subjects").getArray()).length, List.of((String[]) rs.getArray("names").getArray()), Status.valueOf(rs.getString("status")), rs.getString("note"), rs.getString("requester"),
                rs.getObject("requested_at", java.time.OffsetDateTime.class), rs.getString("decider"), rs.getObject("decided_at", java.time.OffsetDateTime.class), rs.getBoolean("own"))).list();
    }

    /** Confirmar é sempre de outra pessoa; desistir pode ser de quem pediu. */
    @PostMapping("/erasures/{id}")
    @PreAuthorize("hasAnyAuthority('PRIVACY_ERASE', 'PRIVACY_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void decide(@PathVariable UUID id, @Valid @RequestBody Decision body) {
        assertWholeCompany();
        record Open(Subject kind, UUID[] subjects, UUID requestedBy) {}
        var q = db.sql("select kind, subjects, requested_by from erasure_request where id = :id and status = 'OPEN' for update").param("id", id)
                .query((rs, i) -> new Open(Subject.valueOf(rs.getString(1)), (UUID[]) rs.getArray(2).getArray(), rs.getObject(3, UUID.class))).optional().orElseThrow(ApiException::notFound);
        boolean own = q.requestedBy().equals(Actor.require().userId());
        if (body.approved() && own) throw ApiException.conflict("O pedido é seu: outra pessoa precisa confirmar.");
        if (!own && !Actor.require().can(Permission.PRIVACY_ERASE)) throw ApiException.forbidden("O seu perfil não confirma eliminações.");
        if (!body.approved() && !own && text(body.note()).isEmpty()) throw ApiException.invalid("Explique por que está recusando.");
        if (body.approved()) {
            assertErasable(q.kind(), q.subjects());
            erase(q.kind(), q.subjects());
        }
        db.sql("update erasure_request set status = :status, note = :note, decided_by = ctx_user(), decided_at = now() where id = :id")
                .param("status", body.approved() ? "DONE" : "REFUSED").param("note", text(body.note())).param("id", id).update();
        notifications.send(List.of(q.requestedBy()), false, body.approved() ? "Eliminação confirmada" : "Eliminação recusada", "/administracao/privacidade");
        audit.record(body.approved() ? "ERASURE_CONFIRMED" : "ERASURE_REFUSED", "ERASURE", id, Map.of("kind", q.kind(), "count", q.subjects().length));
    }

    /** Só vale para quem está na lista de prazo encerrado. É conferido ao pedir, ao confirmar e, para colaboradores, de novo no banco. */
    private void assertErasable(Subject kind, UUID[] ids) {
        String due = kind == Subject.PEOPLE ? "select employee_id as id from employee_retention where expires_on <= brazil_today()" : CANDIDATES;
        if (db.sql("select count(*) from (" + due + ") x where id = any(:ids)").param("ids", ids).query(Long.class).single() != ids.length)
            throw ApiException.conflict("Alguém desta lista ainda está no prazo de guarda. Atualize a página e confira.");
        if (kind == Subject.PEOPLE && db.sql("select exists (select 1 from privacy_request where employee_id = any(:ids) and status = 'OPEN')").param("ids", ids).query(Boolean.class).single())
            throw ApiException.conflict("Há um pedido de titular em aberto de alguém desta lista. Responda ao pedido antes: depois não haverá mais o que entregar.");
    }

    private void erase(Subject kind, UUID[] ids) {
        if (kind == Subject.PEOPLE) hub.anonymize(List.of(ids));
        for (var id : ids) {
            if (kind == Subject.CANDIDATES) db.sql("select erase_candidate(:id)").param("id", id).query().listOfRows();
            audit.record(kind == Subject.PEOPLE ? "PERSON_ANONYMIZED" : "CANDIDATE_DELETED", kind == Subject.PEOPLE ? "PERSON" : "CANDIDATE", id, Map.of());
        }
    }

    private void assertPerson(UUID id) {
        if (db.sql("select 1 from employee e where e.id = :id" + PeopleFilter.scope()).params(PeopleFilter.scopeParams()).param("id", id).query(Integer.class).optional().isEmpty()) throw ApiException.notFound();
    }

    private static String text(String value) { return value == null ? "" : value.strip(); }
}
