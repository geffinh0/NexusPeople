package com.nexuspeople.company;

import com.nexuspeople.access.Actor;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Unidades, departamentos, cargos e centros de custo: mesma forma, mesmas operações. */
@RestController
@RequestMapping("/api/structure")
@Transactional
public class StructureController {
    enum Kind {
        UNITS("unit"), DEPARTMENTS("department"), POSITIONS("job_position"), COST_CENTERS("cost_center");
        final String table;
        Kind(String table) { this.table = table; }
    }

    record Item(UUID id, String name, String code, boolean active) {}
    record Input(@NotBlank(message = "Informe o nome.") @Size(max = 200) String name, @Size(max = 50) String code, Boolean active) {}

    private final JdbcClient db;
    private final Audit audit;

    StructureController(JdbcClient db, Audit audit) {
        this.db = db;
        this.audit = audit;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('MEMBER')")
    public Map<Kind, List<Item>> all() {
        return Arrays.stream(Kind.values()).collect(Collectors.toMap(k -> k, k ->
                db.sql("select id, name, code, active from " + k.table + " order by lower(name)").query(Item.class).list()));
    }

    @PostMapping("/{kind}")
    @PreAuthorize("hasAuthority('ORG_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Item create(@PathVariable Kind kind, @Valid @RequestBody Input body) {
        assertWholeCompany();
        var item = db.sql("insert into " + kind.table + " (tenant_id, name, code) values (ctx_tenant(), :name, :code) returning id, name, code, active")
                .param("name", body.name().trim()).param("code", blankToNull(body.code())).query(Item.class).single();
        audit.record("STRUCTURE_CREATED", kind.name(), item.id(), Map.of("name", item.name()));
        return item;
    }

    @PutMapping("/{kind}/{id}")
    @PreAuthorize("hasAuthority('ORG_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable Kind kind, @PathVariable UUID id, @Valid @RequestBody Input body) {
        assertWholeCompany();
        boolean active = body.active() == null || body.active();
        int changed = db.sql("update " + kind.table + " set name = :name, code = :code, active = :active where id = :id")
                .param("name", body.name().trim()).param("code", blankToNull(body.code())).param("active", active).param("id", id).update();
        if (changed == 0) throw ApiException.notFound();
        audit.record("STRUCTURE_CHANGED", kind.name(), id, Map.of("name", body.name().trim(), "active", active));
    }

    /** Unidades, departamentos e cargos são usados pela empresa toda. */
    private static void assertWholeCompany() {
        var me = Actor.require();
        if (!me.departmentIds().isEmpty() || !me.unitIds().isEmpty()) throw ApiException.forbidden("A estrutura é da empresa toda e o seu acesso é restrito a parte dela.");
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
