package com.nexuspeople.datahub;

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

import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@Transactional
public class SourceController {
    enum Category { PAYROLL, TIME, BENEFITS, RECRUITING, OCCUPATIONAL_HEALTH, DOCUMENTS, HR, OTHER }
    enum Method { API, WEBHOOK, FILE, DATABASE, MANUAL }

    record Source(UUID id, String name, String vendor, Category category, Method method, Integer freshnessDays, boolean active,
                  boolean builtin, String notes, OffsetDateTime lastReceivedAt, boolean stale, long people) {}
    record Input(@NotBlank(message = "Informe o nome da fonte.") @Size(max = 120) String name, @Size(max = 120) String vendor,
                 @NotNull(message = "Escolha a categoria.") Category category, @NotNull(message = "Escolha a forma de integração.") Method method,
                 @Min(value = 1, message = "O prazo de atualização mínimo é 1 dia.") @Max(value = 3650, message = "Prazo de atualização muito longo.") Integer freshnessDays,
                 @Size(max = 2000) String notes, @NotNull Boolean active) {}
    record Authority(EmployeeField field, String label, boolean sensitive, UUID sourceId) {}
    record Effect(long people) {}
    record AuthorityInput(UUID sourceId) {}

    static final String STALE = "(s.freshness_days is not null and s.last_received_at < now() - make_interval(days => s.freshness_days))";

    private final JdbcClient db;
    private final EmployeeHub hub;
    private final Audit audit;

    SourceController(JdbcClient db, EmployeeHub hub, Audit audit) {
        this.db = db;
        this.hub = hub;
        this.audit = audit;
    }

    @GetMapping("/api/sources")
    @PreAuthorize("hasAnyAuthority('SOURCES_VIEW', 'PEOPLE_EDIT')")
    public List<Source> list() {
        return db.sql("select s.*, coalesce(" + STALE + """
                , false) as stale, (select count(distinct c.employee_id) from employee_claim c where c.source_id = s.id) as people
                from data_source s order by s.builtin, lower(s.name)""").query(Source.class).list();
    }

    @PostMapping("/api/sources")
    @PreAuthorize("hasAuthority('SOURCES_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public void create(@Valid @RequestBody Input body) {
        UUID id = bind(db.sql("""
                insert into data_source (tenant_id, name, vendor, category, method, freshness_days, notes, active)
                values (ctx_tenant(), :name, :vendor, :category, :method, :freshness, :notes, :active) returning id"""), body)
                .query(UUID.class).single();
        audit.record("SOURCE_CREATED", "SOURCE", id, Map.of("name", body.name().trim(), "method", body.method()));
    }

    @PutMapping("/api/sources/{id}")
    @PreAuthorize("hasAuthority('SOURCES_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable UUID id, @Valid @RequestBody Input body) {
        int changed = bind(db.sql("""
                update data_source set name = :name, vendor = :vendor, category = :category, method = :method,
                    freshness_days = :freshness, notes = :notes, active = :active
                where id = :id and not builtin"""), body).param("id", id).update();
        if (changed == 0) throw ApiException.notFound();
        audit.record("SOURCE_CHANGED", "SOURCE", id, Map.of("name", body.name().trim(), "active", body.active()));
    }

    @GetMapping("/api/authorities")
    @PreAuthorize("hasAuthority('SOURCES_VIEW')")
    public List<Authority> authorities() {
        var current = hub.authorities();
        return Arrays.stream(EmployeeField.values()).map(f -> new Authority(f, f.label, f.sensitive, current.get(f))).toList();
    }

    /** Quantas pessoas passam a mostrar outro valor se esta fonte virar a oficial do campo. */
    @GetMapping("/api/authorities/{field}/effect")
    @PreAuthorize("hasAuthority('SOURCES_MANAGE')")
    @Transactional(readOnly = true)
    public Effect effect(@PathVariable EmployeeField field, @RequestParam UUID source) {
        return new Effect(db.sql("""
                select count(*) from employee_claim c join employee_claim o on o.employee_id = c.employee_id and o.field = c.field and o.selected
                where c.field = :field and c.source_id = :source and not c.selected and o.compare_key <> c.compare_key""").param("field", field.name()).param("source", source).query(Long.class).single());
    }

    @PutMapping("/api/authorities/{field}")
    @PreAuthorize("hasAuthority('SOURCES_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setAuthority(@PathVariable EmployeeField field, @RequestBody AuthorityInput body) {
        String source = "nenhuma";
        if (body.sourceId() == null) {
            db.sql("delete from source_authority where field = :field").param("field", field.name()).update();
        } else {
            source = db.sql("select name from data_source where id = :id").param("id", body.sourceId()).query(String.class).optional()
                    .orElseThrow(ApiException::notFound);
            db.sql("""
                    insert into source_authority (tenant_id, field, source_id) values (ctx_tenant(), :field, :source)
                    on conflict (tenant_id, field) do update set source_id = excluded.source_id""")
                    .param("field", field.name()).param("source", body.sourceId()).update();
        }
        hub.reapply(field);
        audit.record("AUTHORITY_CHANGED", "SOURCE", body.sourceId(), Map.of("field", field.label, "source", source));
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec sql, Input b) {
        return sql.param("name", b.name().trim()).param("vendor", b.vendor() == null || b.vendor().isBlank() ? null : b.vendor().trim())
                .param("category", b.category().name()).param("method", b.method().name()).param("freshness", b.freshnessDays())
                .param("notes", b.notes() == null ? "" : b.notes().trim()).param("active", b.active());
    }
}
