package com.nexuspeople.imports;

import com.nexuspeople.access.Actor;
import com.nexuspeople.shared.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/imports")
public class ImportController {
    record Created(UUID id) {}
    record PreviewRequest(Options options, Plan.Outcome only, int page, YearMonth referenceMonth) {}
    record RevealRequest(@NotNull Options options, @NotNull @Size(max = 200) List<Integer> lines) {}
    /** @param referenceMonth de qual mês é a folha, quando o arquivo traz salário */
    record RunRequest(@NotNull Options options, boolean saveTemplate, YearMonth referenceMonth) {}
    record Run(UUID id, String fileName, UUID sourceId, String sourceName, String status, String actor, boolean mine, OffsetDateTime createdAt,
               OffsetDateTime finishedAt, int created, int updated, int unchanged, int skipped, int pending, int failed) {}
    record Issue(int line, String kind, String externalId, String name, List<String> messages) {}

    private static final String RUN = """
            select i.*, s.name as source_name, coalesce(m.display_name, u.email) as actor, i.created_by = ctx_user() as mine
            from import_run i join data_source s on s.id = i.source_id join app_user u on u.id = i.created_by
            left join membership m on m.user_id = i.created_by and m.tenant_id = i.tenant_id
            """;

    private final JdbcClient db;
    private final ImportService imports;

    ImportController(JdbcClient db, ImportService imports) {
        this.db = db;
        this.imports = imports;
    }

    /** Rascunhos aparecem só para quem os enviou. */
    @GetMapping
    @PreAuthorize("hasAnyAuthority('SOURCES_VIEW', 'IMPORTS_RUN')")
    @Transactional(readOnly = true)
    public List<Run> list(@RequestParam(required = false) UUID source) {
        return db.sql(RUN + """
                where (i.status = 'DONE' or i.created_by = ctx_user() and i.status in ('DRAFT', 'EXPIRED'))
                  and (cast(:source as uuid) is null or i.source_id = cast(:source as uuid))
                order by i.created_at desc limit 100""").param("source", source == null ? null : source.toString()).query(Run.class).list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('SOURCES_VIEW', 'IMPORTS_RUN')")
    @Transactional(readOnly = true)
    public Run get(@PathVariable UUID id) {
        return db.sql(RUN + "where i.id = :id and (i.status = 'DONE' or i.created_by = ctx_user())").param("id", id).query(Run.class).optional()
                .orElseThrow(ApiException::notFound);
    }

    /** Traz nomes de pessoas de toda a empresa, por isso não atende quem tem acesso restrito. */
    @GetMapping("/{id}/issues")
    @PreAuthorize("hasAuthority('IMPORTS_RUN')")
    @Transactional(readOnly = true)
    public List<Issue> issues(@PathVariable UUID id) {
        var me = Actor.require();
        if (!me.departmentIds().isEmpty() || !me.unitIds().isEmpty()) throw ApiException.forbidden("O seu acesso é restrito a parte da empresa.");
        return db.sql("select * from import_issue where import_id = :id order by line").param("id", id)
                .query((rs, i) -> new Issue(rs.getInt("line"), rs.getString("kind"), rs.getString("external_id"), rs.getString("name"),
                        List.of((String[]) rs.getArray("messages").getArray()))).list();
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('IMPORTS_RUN')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created upload(@RequestParam UUID sourceId, @RequestParam MultipartFile file) throws IOException {
        return new Created(imports.upload(sourceId, file.getOriginalFilename(), file.getBytes()));
    }

    @PostMapping("/{id}/preview")
    @PreAuthorize("hasAuthority('IMPORTS_RUN')")
    public ImportService.Preview preview(@PathVariable UUID id, @RequestBody PreviewRequest body) {
        return imports.preview(id, body.options(), body.only(), body.page(), body.referenceMonth());
    }

    @PostMapping("/{id}/sensitive")
    @PreAuthorize("hasAuthority('IMPORTS_RUN') and hasAuthority('PEOPLE_SENSITIVE')")
    public Map<Integer, Map<String, String>> reveal(@PathVariable UUID id, @Valid @RequestBody RevealRequest body) { return imports.reveal(id, body.options(), body.lines()); }

    @PostMapping("/{id}/run")
    @PreAuthorize("hasAuthority('IMPORTS_RUN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void run(@PathVariable UUID id, @Valid @RequestBody RunRequest body) { imports.run(id, body.options(), body.saveTemplate(), body.referenceMonth()); }

    @PostMapping("/{id}/discard")
    @PreAuthorize("hasAuthority('IMPORTS_RUN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void discard(@PathVariable UUID id) { imports.discard(id); }
}
