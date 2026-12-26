package com.nexuspeople.documents;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.operations.ProcessController;
import com.nexuspeople.recruiting.RecruitingController;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import com.nexuspeople.shared.NexusProperties;
import com.nexuspeople.shared.Vault;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Documentos de colaboradores e processos. O arquivo é cifrado antes de ir ao banco, só sai como download e cada
 * download fica na auditoria.
 */
@RestController
@Transactional
public class DocumentController {
    static final int PAGE_SIZE = 50;

    record Category(UUID id, String name, boolean restricted, boolean required, boolean perLink, Integer retentionYears, boolean active) {}
    record CategoryInput(@NotBlank(message = "Informe o nome.") @Size(max = 80) String name, boolean restricted, boolean required, Boolean perLink,
                         @Min(0) @Max(100) Integer retentionYears, boolean active) {}
    /** @param file nome do arquivo mais recente; nulo quando só há um endereço externo */
    record Row(UUID id, UUID categoryId, String category, boolean restricted, String title, LocalDate expiresOn, boolean expired, String externalUrl, String file, Long size,
               int versions, UUID employeeId, String employee, UUID processId, String process, String author, OffsetDateTime updatedAt, boolean canEdit) {}
    record Page(List<Row> items, long total) {}
    record Version(int number, String fileName, long size, String author, OffsetDateTime uploadedAt) {}
    record Missing(UUID employeeId, String employee, String department, UUID categoryId, String category) {}
    /** @param hidden categorias obrigatórias restritas que quem consulta não pode acompanhar */
    record MissingPage(List<Missing> items, long total, long hidden) {}
    record Summary(long expired, long expiring, long missing) {}
    record Edit(@NotNull(message = "Escolha a categoria.") UUID categoryId, @Size(max = 200) String title, LocalDate expiresOn, @Size(max = 1000) String externalUrl) {}
    record Created(UUID id) {}
    private record Target(UUID id, UUID employeeId, boolean restricted, String category, boolean canEdit) {}

    private final JdbcClient db;
    private final Vault vault;
    private final Audit audit;
    private final long quota;

    DocumentController(JdbcClient db, Vault vault, Audit audit, NexusProperties properties) {
        this.db = db;
        this.vault = vault;
        this.audit = audit;
        this.quota = properties.documentsQuotaMb() * 1024 * 1024;
    }

    ////////////////////////////////////////////////////////////// quem vê e quem altera

    /**
     * Documentos (alias d, categoria c) que a pessoa pode ver. Pelo cadastro, vale o mesmo recorte de Pessoas. Quem só participa
     * de um processo vê o que ela própria enviou.
     */
    static String visible() {
        var me = Actor.require();
        boolean views = me.can(Permission.DOCUMENTS_VIEW);
        String category = me.can(Permission.DOCUMENTS_RESTRICTED) ? "true" : "(not c.restricted or d.created_by = ctx_user())";
        String person = views && me.can(Permission.PEOPLE_VIEW) ? "exists (select 1 from employee e where e.id = d.employee_id" + PeopleFilter.scope() + ")" : "false";
        String process = me.can(Permission.TASKS_USE) ? "(d.created_by = ctx_user()" + (views ? " or d.employee_id is null" : "") + ") and exists (select 1 from process p where p.id = d.process_id and "
                + ProcessController.visible() + ")" : "false";
        String candidate = RecruitingController.sees() ? (me.can(Permission.RECRUITING_MANAGE) ? "" : "d.employee_id is null and ") + "exists (select 1 from candidate k join vacancy v on v.id = k.vacancy_id where k.id = d.candidate_id" + RecruitingController.scope() + ")" : "false";
        return "(" + category + " and (" + person + " or " + process + " or " + candidate + "))";
    }

    private static boolean attaches() { return Actor.require().can(Permission.DOCUMENTS_ATTACH) || Actor.require().can(Permission.DOCUMENTS_MANAGE); }

    /** Quem gerencia documentos altera os que vê; quem anexa, os que enviou; e quem só participa de um processo, os seus enquanto ele está aberto. */
    private static String editable() {
        return Actor.require().can(Permission.DOCUMENTS_MANAGE) ? "true"
                : "(" + (attaches() ? "d.created_by = ctx_user() or " : "") + "d.created_by = ctx_user() and exists (select 1 from process o where o.id = d.process_id and o.status = 'OPEN')"
                + (Actor.require().can(Permission.RECRUITING_MANAGE) ? " or d.candidate_id is not null and d.employee_id is null)" : ")");
    }

    private Target target(UUID id) {
        return db.sql("select d.id, d.employee_id, c.restricted, c.name as category, " + editable() + " as can_edit from document d join document_category c on c.id = d.category_id where d.id = :id and "
                + visible()).params(PeopleFilter.scopeParams()).param("id", id).query(Target.class).optional().orElseThrow(ApiException::notFound);
    }

    private Target toEdit(UUID id) {
        var target = target(id);
        if (!target.canEdit()) throw ApiException.forbidden("Só quem enviou ou gerencia documentos pode alterar este.");
        return target;
    }

    ////////////////////////////////////////////////////////////// consulta

    @GetMapping("/api/documents")
    @PreAuthorize("hasAnyAuthority('DOCUMENTS_VIEW', 'TASKS_USE', 'RECRUITING_MANAGE', 'RECRUITING_TAKE_PART')")
    @Transactional(readOnly = true)
    public Page list(@RequestParam(required = false) UUID employee, @RequestParam(required = false) UUID process, @RequestParam(required = false) UUID candidate,
                     @RequestParam(required = false) UUID category, @RequestParam(required = false) UUID department, @RequestParam(required = false) UUID unit,
                     @RequestParam(defaultValue = "all") String state, @RequestParam(defaultValue = "30") int days, @RequestParam(defaultValue = "0") int page) {
        var where = new StringBuilder(" where ").append(visible());
        var params = PeopleFilter.scopeParams();
        if (employee != null) { where.append(" and d.employee_id = :employee"); params.put("employee", employee); }
        if (process != null) { where.append(" and d.process_id = :process"); params.put("process", process); }
        if (candidate != null) { where.append(" and d.candidate_id = :candidate"); params.put("candidate", candidate); }
        else where.append(" and (d.employee_id is not null or d.process_id is not null)"); // currículos ficam na página do candidato
        if (category != null) { where.append(" and d.category_id = :category"); params.put("category", category); }
        if (department != null || unit != null) {
            where.append(" and exists (select 1 from employee e where e.id = d.employee_id").append(PeopleFilter.of(department, unit).place("e")).append(")");
            params.put("department", department);
            params.put("unit", unit);
        }
        if (state.equals("expired")) where.append(" and ").append(CURRENT).append(" and d.expires_on < brazil_today()");
        if (state.equals("expiring")) {
            where.append(" and ").append(CURRENT).append(" and d.expires_on between brazil_today() and brazil_today() + :days");
            params.put("days", Math.clamp(days, 0, 400));
        }
        String from = " from document d join document_category c on c.id = d.category_id";
        long total = db.sql("select count(*)" + from + where).params(params).query(Long.class).single();
        String seen = Actor.require().can(Permission.PEOPLE_VIEW) ? "true" + PeopleFilter.scope() : "false";
        var items = db.sql("select d.id, d.category_id, c.name as category, c.restricted, d.title, d.expires_on, coalesce(d.expires_on < brazil_today(), false) as expired, d.external_url,"
                + " v.file_name as file, v.size, coalesce(v.number, 0) as versions, e.id as employee_id, e.full_name as employee, d.process_id, pr.name as process, m.display_name as author, d.updated_at, "
                + editable() + " as can_edit" + from + " left join process pr on pr.id = d.process_id left join employee e on e.id = d.employee_id and " + seen
                + " left join membership m on m.user_id = d.created_by"
                + " left join lateral (select file_name, size, number from document_version x where x.document_id = d.id order by number desc limit 1) v on true" + where
                + (state.equals("all") ? " order by d.updated_at desc" : " order by d.expires_on") + ", d.id limit " + PAGE_SIZE + " offset :offset")
                .params(params).param("offset", (long) Math.max(page, 0) * PAGE_SIZE).query(Row.class).list();
        return new Page(items, total);
    }

    /** O vencimento só importa para quem está ou vai entrar no quadro, e enquanto não houver outro mais novo no lugar. */
    private static final String CURRENT = "not document_renewed(d) and not exists (select 1 from employee x where x.id = d.employee_id and employee_situation(x.status, x.hired_on, x.terminated_on, brazil_today()) in ('TERMINATED', 'WITHDRAWN'))";

    @GetMapping("/api/documents/{id}/versions")
    @PreAuthorize("hasAnyAuthority('DOCUMENTS_VIEW', 'TASKS_USE', 'RECRUITING_MANAGE', 'RECRUITING_TAKE_PART')")
    @Transactional(readOnly = true)
    public List<Version> versions(@PathVariable UUID id) {
        target(id);
        return db.sql("select v.number, v.file_name, v.size, m.display_name as author, v.uploaded_at from document_version v left join membership m on m.user_id = v.uploaded_by"
                + " where v.document_id = :id order by v.number desc").param("id", id).query(Version.class).list();
    }

    /** Quem está no quadro sem um documento válido de cada categoria obrigatória. */
    @GetMapping("/api/documents/missing")
    @PreAuthorize("hasAuthority('DOCUMENTS_VIEW') and hasAuthority('PEOPLE_VIEW')")
    @Transactional(readOnly = true)
    public MissingPage missing(@RequestParam(required = false) UUID category, @RequestParam(required = false) UUID department, @RequestParam(required = false) UUID unit,
                               @RequestParam(defaultValue = "0") int page) {
        var filter = PeopleFilter.of("PRESENT", department, unit);
        String sql = missingFrom() + filter.where() + MISSING + (category == null ? "" : " and c.id = :category");
        long total = db.sql("select count(*)" + sql).params(filter.params()).param("category", category).query(Long.class).single();
        return new MissingPage(db.sql("select e.id as employee_id, e.full_name as employee, dp.name as department, c.id as category_id, c.name as category" + sql
                + " order by lower(e.full_name), e.id, lower(c.name) limit " + PAGE_SIZE + " offset :offset").params(filter.params()).param("category", category)
                .param("offset", (long) Math.max(page, 0) * PAGE_SIZE).query(Missing.class).list(), total,
                Actor.require().can(Permission.DOCUMENTS_RESTRICTED) ? 0 : db.sql("select count(*) from document_category where required and active and restricted").query(Long.class).single());
    }

    private static String missingFrom() {
        return " from employee e left join department dp on dp.id = e.department_id join document_category c on c.required and c.active"
                + (Actor.require().can(Permission.DOCUMENTS_RESTRICTED) ? "" : " and not c.restricted");
    }
    private static final String MISSING = " and not exists (select 1 from document d where d.employee_id = e.id and d.category_id = c.id and (d.expires_on is null or d.expires_on >= brazil_today())"
            + " and (not c.per_link or (d.created_at at time zone 'America/Sao_Paulo')::date > coalesce((select max(l.terminated_on) from employee_period l where l.employee_id = e.id), '-infinity')))"; // quem voltou assina outro contrato

    @GetMapping("/api/documents/summary")
    @PreAuthorize("hasAuthority('DOCUMENTS_VIEW') and hasAuthority('PEOPLE_VIEW')")
    @Transactional(readOnly = true)
    public Summary summary(@RequestParam(required = false) UUID department, @RequestParam(required = false) UUID unit) {
        var filter = PeopleFilter.of("PRESENT", department, unit);
        return db.sql("select count(*) filter (where d.expires_on < brazil_today()) as expired, count(*) filter (where d.expires_on >= brazil_today()) as expiring,"
                + " (select count(*)" + missingFrom() + filter.where() + MISSING + ") as missing"
                + " from document d join document_category c on c.id = d.category_id where d.expires_on <= brazil_today() + 30 and " + CURRENT + " and " + visible()
                + (department == null && unit == null ? "" : " and exists (select 1 from employee e where e.id = d.employee_id" + filter.place("e") + ")"))
                .params(filter.params()).query(Summary.class).single();
    }

    ////////////////////////////////////////////////////////////// envio e alteração

    @PostMapping("/api/documents")
    @PreAuthorize("hasAnyAuthority('DOCUMENTS_ATTACH', 'DOCUMENTS_MANAGE', 'TASKS_USE', 'RECRUITING_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(@RequestParam(required = false) MultipartFile file, @RequestParam(required = false) UUID employeeId, @RequestParam(required = false) UUID processId, @RequestParam(required = false) UUID candidateId,
                          @RequestParam UUID categoryId, @RequestParam(required = false) String title, @RequestParam(required = false) LocalDate expiresOn,
                          @RequestParam(required = false) String externalUrl) {
        var me = Actor.require();
        if (java.util.stream.Stream.of(employeeId, processId, candidateId).filter(java.util.Objects::nonNull).count() != 1) throw ApiException.invalid("Diga de quem ou de qual processo é o documento.");
        String url = url(externalUrl);
        var content = file == null && url != null ? null : DocumentFile.of(file);
        if (processId != null) {
            record Process(UUID employeeId, String status) {}
            var process = !me.can(Permission.TASKS_USE) ? null : db.sql("select p.employee_id, p.status from process p where p.id = :id and " + ProcessController.visible())
                    .param("id", processId).query(Process.class).optional().orElse(null);
            if (process == null) throw ApiException.notFound();
            if (!process.status().equals("OPEN") && !me.can(Permission.DOCUMENTS_MANAGE)) throw ApiException.conflict("O processo já foi encerrado.");
            employeeId = process.employeeId();
        } else if (candidateId != null) {
            var employee = !me.can(Permission.RECRUITING_MANAGE) ? List.<UUID[]>of() : db.sql("select k.employee_id from candidate k join vacancy v on v.id = k.vacancy_id where k.id = :id" + RecruitingController.scope())
                    .params(PeopleFilter.scopeParams()).param("id", candidateId).query((rs, i) -> new UUID[]{rs.getObject(1, UUID.class)}).list();
            if (employee.isEmpty()) throw ApiException.notFound();
            employeeId = employee.getFirst()[0];
        } else {
            if (!attaches() || !me.can(Permission.PEOPLE_VIEW)) throw ApiException.forbidden("O seu perfil não anexa documentos ao cadastro.");
            if (db.sql("select 1 from employee e where e.id = :id" + PeopleFilter.scope()).params(PeopleFilter.scopeParams()).param("id", employeeId).query(Integer.class).optional().isEmpty())
                throw ApiException.notFound();
        }
        if (employeeId != null && db.sql("select exists (select 1 from employee where id = :id and anonymized_at is not null)").param("id", employeeId).query(Boolean.class).single())
            throw ApiException.conflict("Este cadastro foi anonimizado e não recebe mais documentos.");
        assertCategory(categoryId);
        if (title != null && title.length() > 200) throw ApiException.invalid("O título passa de 200 caracteres.");
        UUID id = db.sql("""
                insert into document (tenant_id, category_id, employee_id, process_id, candidate_id, title, expires_on, external_url, created_by)
                values (ctx_tenant(), :category, :employee, :process, :candidate, :title, :expires, :url, ctx_user()) returning id""")
                .param("category", categoryId).param("employee", employeeId, java.sql.Types.OTHER).param("process", processId, java.sql.Types.OTHER)
                .param("candidate", candidateId, java.sql.Types.OTHER).param("title", title == null ? "" : title.strip()).param("expires", expiresOn).param("url", url).query(UUID.class).single();
        if (content != null) store(id, content);
        record("DOCUMENT_ADDED", target(id), Map.of());
        return new Created(id);
    }

    @PostMapping("/api/documents/{id}/versions")
    @PreAuthorize("hasAnyAuthority('DOCUMENTS_ATTACH', 'DOCUMENTS_MANAGE', 'TASKS_USE', 'RECRUITING_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void addVersion(@PathVariable UUID id, @RequestParam MultipartFile file) {
        var target = toEdit(id);
        db.sql("select id from document where id = :id for update").param("id", id).query(UUID.class).single();
        store(id, DocumentFile.of(file));
        db.sql("update document set updated_at = now() where id = :id").param("id", id).update();
        record("DOCUMENT_VERSION_ADDED", target, Map.of());
    }

    @PutMapping("/api/documents/{id}")
    @PreAuthorize("hasAnyAuthority('DOCUMENTS_ATTACH', 'DOCUMENTS_MANAGE', 'TASKS_USE', 'RECRUITING_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable UUID id, @Valid @RequestBody Edit body) {
        toEdit(id);
        String url = url(body.externalUrl());
        if (url == null && !db.sql("select exists (select 1 from document_version where document_id = :id)").param("id", id).query(Boolean.class).single())
            throw ApiException.invalid("Informe o endereço ou envie o arquivo.");
        if (!db.sql("select category_id from document where id = :id").param("id", id).query(UUID.class).single().equals(body.categoryId())) {
            assertCategory(body.categoryId());
            assertNotRequired(id);
        }
        db.sql("update document set category_id = :category, title = :title, expires_on = :expires, external_url = :url, updated_at = now() where id = :id")
                .param("category", body.categoryId()).param("title", body.title() == null ? "" : body.title().strip()).param("expires", body.expiresOn()).param("url", url).param("id", id).update();
        // Quem não vê a categoria restrita deixa de ver o documento, se não foi quem o enviou.
        db.sql("select d.id, d.employee_id, c.restricted, c.name as category, true as can_edit from document d join document_category c on c.id = d.category_id where d.id = :id")
                .param("id", id).query(Target.class).optional().ifPresent(t -> record("DOCUMENT_CHANGED", t, Map.of()));
    }

    @GetMapping("/api/documents/{id}/file")
    @PreAuthorize("hasAnyAuthority('DOCUMENTS_VIEW', 'TASKS_USE', 'RECRUITING_MANAGE', 'RECRUITING_TAKE_PART')")
    public ResponseEntity<byte[]> download(@PathVariable UUID id, @RequestParam(required = false) Integer version) {
        var target = target(id);
        record Stored(UUID id, int number, String fileName, byte[] content) {}
        var file = db.sql("select id, number, file_name, content from document_version where document_id = :id and (cast(:number as int) is null or number = :number) order by number desc limit 1")
                .param("id", id).param("number", version, java.sql.Types.INTEGER).query((rs, i) -> new Stored(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3), rs.getBytes(4))).optional().orElseThrow(ApiException::notFound);
        record("DOCUMENT_DOWNLOADED", target, Map.of("version", file.number()));
        // Nunca aberto dentro da página: um arquivo enviado por alguém não roda com a sessão de quem o lê.
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(file.fileName(), StandardCharsets.UTF_8).build().toString()).body(vault.decrypt(file.content(), context(file.id())));
    }

    @DeleteMapping("/api/documents/{id}")
    @PreAuthorize("hasAnyAuthority('DOCUMENTS_ATTACH', 'DOCUMENTS_MANAGE', 'TASKS_USE', 'RECRUITING_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        var target = toEdit(id);
        assertNotRequired(id);
        record("DOCUMENT_DELETED", target, Map.of());
        db.sql("delete from document where id = :id").param("id", id).update();
    }

    ////////////////////////////////////////////////////////////// categorias

    @GetMapping("/api/document-categories")
    @PreAuthorize("hasAnyAuthority('DOCUMENTS_VIEW', 'DOCUMENTS_ATTACH', 'DOCUMENTS_MANAGE', 'TASKS_USE', 'RECRUITING_MANAGE')")
    @Transactional(readOnly = true)
    public List<Category> categories() {
        return db.sql("select id, name, restricted, required, per_link, retention_years, active from document_category order by active desc, lower(name)").query(Category.class).list();
    }

    @PostMapping("/api/document-categories")
    @PreAuthorize("hasAuthority('DOCUMENTS_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created addCategory(@Valid @RequestBody CategoryInput body) {
        return new Created(saveCategory("insert into document_category (tenant_id, name, restricted, required, per_link, retention_years, active) values (ctx_tenant(), :name, :restricted, :required, coalesce(cast(:link as boolean), false), :years, :active) returning id", null, body));
    }

    @PutMapping("/api/document-categories/{id}")
    @PreAuthorize("hasAuthority('DOCUMENTS_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeCategory(@PathVariable UUID id, @Valid @RequestBody CategoryInput body) {
        saveCategory("update document_category set name = :name, restricted = :restricted, required = :required, per_link = coalesce(cast(:link as boolean), per_link), retention_years = :years, active = :active where id = :id returning id", id, body);
    }

    private UUID saveCategory(String sql, UUID id, CategoryInput body) {
        var me = Actor.require();
        if (!me.departmentIds().isEmpty() || !me.unitIds().isEmpty()) throw ApiException.forbidden("As categorias valem para a empresa toda; peça a quem tem acesso a ela inteira.");
        // Abrir uma categoria restrita revela o que já está nela.
        if (id != null && !me.can(Permission.DOCUMENTS_RESTRICTED) && db.sql("select restricted from document_category where id = :id").param("id", id).query(Boolean.class).optional().orElse(false))
            throw ApiException.forbidden("Só quem vê documentos restritos pode alterar esta categoria.");
        var before = id == null ? null : db.sql("select id, name, restricted, required, per_link, retention_years, active from document_category where id = :id").param("id", id).query(Category.class).optional().orElse(null);
        UUID saved = db.sql(sql).param("id", id, java.sql.Types.OTHER).param("name", body.name().strip()).param("restricted", body.restricted()).param("required", body.required()).param("link", body.perLink(), java.sql.Types.BOOLEAN)
                .param("years", body.retentionYears(), java.sql.Types.INTEGER).param("active", body.active()).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        audit.record("DOCUMENT_CATEGORY_SAVED", "DOCUMENT_CATEGORY", saved, Map.of("name", body.name().strip(), "restricted", body.restricted(), "required", body.required(), "active", body.active(),
                "retentionYears", (before == null || java.util.Objects.equals(before.retentionYears(), body.retentionYears()) ? "" : years(before.retentionYears()) + " → ") + years(body.retentionYears())));
        return saved;
    }

    private static String years(Integer years) { return years == null ? "prazo da empresa" : years + (years == 1 ? " ano" : " anos"); }

    ////////////////////////////////////////////////////////////// apoio

    private void store(UUID document, DocumentFile file) {
        long used = db.sql("select coalesce(sum(size), 0) from document_version").query(Long.class).single();
        if (used + file.content().length > quota) throw ApiException.conflict("O espaço para documentos da empresa acabou. Exclua o que não é mais necessário ou peça mais espaço a quem cuida da plataforma.");
        UUID id = UUID.randomUUID();
        db.sql("""
                insert into document_version (id, tenant_id, document_id, number, file_name, size, content, uploaded_by)
                select :id, ctx_tenant(), :document, coalesce(max(number), 0) + 1, :name, :size, :content, ctx_user() from document_version where document_id = :document""")
                .param("id", id).param("document", document).param("name", file.name()).param("size", (long) file.content().length)
                .param("content", vault.encrypt(file.content(), context(id))).update();
    }

    private static String context(UUID version) { return Actor.require().tenantId() + "|document|" + version; }

    /** O processo só pôde ser concluído por causa deste documento; sem outro no lugar, a prova dele sumiria. */
    private void assertNotRequired(UUID id) {
        db.sql("""
                select p.name from document d join process p on p.status = 'DONE' and d.category_id = any(p.required_documents) and (p.id = d.process_id or p.employee_id = d.employee_id)
                where d.id = :id and not exists (select 1 from document o where o.id <> d.id and o.category_id = d.category_id and (o.process_id = p.id or o.employee_id = p.employee_id)) limit 1""")
                .param("id", id).query(String.class).optional().ifPresent(name -> {
            throw ApiException.conflict("Este documento foi exigido para concluir o processo " + name + ". Anexe outro da mesma categoria antes, ou envie uma nova versão deste.");
        });
    }

    private void assertCategory(UUID id) {
        if (!db.sql("select active from document_category where id = :id").param("id", id).query(Boolean.class).optional().orElse(false)) throw ApiException.invalid("Escolha uma categoria em uso.");
    }

    private static String url(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            var uri = URI.create(raw.strip());
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null && raw.length() <= 1000) return uri.toString();
        } catch (IllegalArgumentException e) { /* cai na mensagem abaixo */ }
        throw ApiException.invalid("O endereço precisa começar com https://.");
    }

    /** Sem título nem nome de arquivo, que podem ter o nome da pessoa; a categoria restrita também não aparece. */
    private void record(String action, Target target, Map<String, ?> more) {
        var detail = new HashMap<String, Object>(more);
        detail.put("category", target.restricted() ? "restrita" : target.category());
        audit.record(action, target.employeeId() == null ? "DOCUMENT" : "PERSON", target.employeeId() == null ? target.id() : target.employeeId(), detail);
    }
}
