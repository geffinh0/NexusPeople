package com.nexuspeople.company;

import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Empresas (administração da plataforma) e dados da empresa atual. */
@RestController
@Transactional
public class CompanyController {
    record NewCompany(@NotBlank(message = "Informe o nome da empresa.") @Size(max = 200) String name, String taxId,
                      @NotBlank(message = "Informe o nome de quem vai administrar.") @Size(max = 200) String adminName,
                      @NotBlank(message = "Informe o e-mail de quem vai administrar.") @Email(message = "E-mail inválido.") String adminEmail) {}
    record Created(UUID id, String token) {}
    record Company(UUID id, String name, String taxId, boolean active, OffsetDateTime createdAt) {}
    record CompanyInput(@NotBlank(message = "Informe o nome da empresa.") @Size(max = 200) String name, String taxId) {}
    record Activation(@NotNull Boolean active) {}

    private final JdbcClient db;
    private final CompanyFactory factory;
    private final Audit audit;

    CompanyController(JdbcClient db, CompanyFactory factory, Audit audit) {
        this.db = db;
        this.factory = factory;
        this.audit = audit;
    }

    @GetMapping("/api/platform/companies")
    @PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
    public List<Company> list() {
        return db.sql("select * from tenant order by lower(name)").query(Company.class).list();
    }

    @PostMapping("/api/platform/companies")
    @PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(@Valid @RequestBody NewCompany body) {
        return factory.create(body.name().trim(), Cnpj.normalize(body.taxId()), body.adminName().trim(), body.adminEmail());
    }

    @PutMapping("/api/platform/companies/{id}")
    @PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void activate(@PathVariable UUID id, @Valid @RequestBody Activation body) {
        if (db.sql("update tenant set active = :active where id = :id").param("active", body.active()).param("id", id).update() == 0)
            throw ApiException.notFound();
        audit.record(body.active() ? "COMPANY_ACTIVATED" : "COMPANY_SUSPENDED", "COMPANY", id, Map.of());
    }

    @GetMapping("/api/company")
    @PreAuthorize("hasAuthority('MEMBER')")
    public Company current() {
        return db.sql("select * from tenant where id = ctx_tenant()").query(Company.class).single();
    }

    @PutMapping("/api/company")
    @PreAuthorize("hasAuthority('COMPANY_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@Valid @RequestBody CompanyInput body) {
        db.sql("update tenant set name = :name, tax_id = :taxId where id = ctx_tenant()")
                .param("name", body.name().trim()).param("taxId", Cnpj.normalize(body.taxId())).update();
        audit.record("COMPANY_CHANGED", "COMPANY", null, Map.of("name", body.name().trim()));
    }
}
