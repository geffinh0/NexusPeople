package com.nexuspeople.analytics;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Painéis e relatórios salvos. Só quem criou altera; os compartilhados aparecem para toda a empresa. */
@RestController
@RequestMapping("/api/views")
@Transactional
public class ViewController {
    enum Kind { DASHBOARD, REPORT }
    record View(UUID id, String name, boolean shared, boolean mine, String owner, JsonNode definition) {}
    record Save(@NotBlank(message = "Dê um nome.") @Size(max = 120) String name, boolean shared, @NotNull JsonNode definition) {}
    record Created(UUID id) {}

    private final JdbcClient db;
    private final Audit audit;
    private final ObjectMapper json;

    ViewController(JdbcClient db, Audit audit, ObjectMapper json) {
        this.db = db;
        this.audit = audit;
        this.json = json;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    @Transactional(readOnly = true)
    public List<View> list(@RequestParam Kind kind) {
        return db.sql("""
                select v.id, v.name, v.shared, v.owner_id = ctx_user() as mine, m.display_name as owner, v.definition
                from saved_view v left join membership m on m.user_id = v.owner_id and m.tenant_id = v.tenant_id
                where v.kind = :kind and (v.shared or v.owner_id = ctx_user()) order by lower(v.name)""").param("kind", kind.name())
                .query((rs, i) -> new View(rs.getObject("id", UUID.class), rs.getString("name"), rs.getBoolean("shared"), rs.getBoolean("mine"),
                        rs.getString("owner"), json.readTree(rs.getString("definition")))).list();
    }

    @PostMapping
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(@RequestParam Kind kind, @Valid @RequestBody Save body) {
        assertCanShare(body.shared());
        UUID id = db.sql("""
                insert into saved_view (tenant_id, kind, name, owner_id, shared, definition)
                values (ctx_tenant(), :kind, :name, ctx_user(), :shared, cast(:definition as jsonb)) returning id""")
                .param("kind", kind.name()).param("name", body.name().trim()).param("shared", body.shared()).param("definition", text(body.definition()))
                .query(UUID.class).single();
        audit.record("VIEW_SAVED", kind.name(), id, Map.of("name", body.name().trim(), "shared", body.shared()));
        return new Created(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable UUID id, @Valid @RequestBody Save body) {
        assertCanShare(body.shared());
        String kind = db.sql("""
                update saved_view set name = :name, shared = :shared, definition = cast(:definition as jsonb), updated_at = now()
                where id = :id and owner_id = ctx_user() returning kind""")
                .param("name", body.name().trim()).param("shared", body.shared()).param("definition", text(body.definition())).param("id", id)
                .query(String.class).optional().orElseThrow(ApiException::notFound);
        audit.record("VIEW_SAVED", kind, id, Map.of("name", body.name().trim(), "shared", body.shared()));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('PEOPLE_VIEW')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        var gone = db.sql("delete from saved_view where id = :id and owner_id = ctx_user() returning kind, name").param("id", id)
                .query((rs, i) -> List.of(rs.getString("kind"), rs.getString("name"))).optional().orElseThrow(ApiException::notFound);
        audit.record("VIEW_DELETED", gone.get(0), id, Map.of("name", gone.get(1)));
    }

    private static void assertCanShare(boolean shared) {
        if (shared && !Actor.require().can(Permission.VIEWS_SHARE)) throw ApiException.forbidden("Você não tem permissão para compartilhar com a empresa.");
    }

    private static String text(JsonNode definition) {
        String text = definition.toString();
        if (!definition.isObject() || text.length() > 20_000) throw ApiException.invalid("Definição inválida ou grande demais.");
        return text;
    }
}
