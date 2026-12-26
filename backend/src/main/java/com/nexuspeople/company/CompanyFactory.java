package com.nexuspeople.company;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.InvitationService;
import com.nexuspeople.access.RoleTemplates;
import com.nexuspeople.shared.Audit;
import com.nexuspeople.shared.TenantScope;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

@Component
class CompanyFactory {
    private final JdbcClient db;
    private final TenantScope scope;
    private final RoleTemplates roles;
    private final InvitationService invitations;
    private final Audit audit;

    CompanyFactory(JdbcClient db, TenantScope scope, RoleTemplates roles, InvitationService invitations, Audit audit) {
        this.db = db;
        this.scope = scope;
        this.roles = roles;
        this.invitations = invitations;
        this.audit = audit;
    }

    /** Cria a empresa pronta para uso: perfis padrão, fonte "Cadastro manual" e convite de quem vai administrar. */
    @Transactional
    CompanyController.Created create(String name, String taxId, String adminName, String adminEmail) {
        var actor = Actor.require();
        UUID id = db.sql("insert into tenant (name, tax_id) values (:name, :taxId) returning id")
                .param("name", name).param("taxId", taxId).query(UUID.class).single();
        audit.write(null, actor.userId(), actor.name(), "COMPANY_CREATED", "COMPANY", id, Map.of("name", name));

        scope.enter(actor.userId(), id, true);
        roles.createFor(id);
        db.sql("""
                insert into data_source (tenant_id, name, category, method, builtin, notes)
                values (:id, 'Cadastro manual', 'HR', 'MANUAL', true, 'Informações digitadas diretamente no NEXUS PEOPLE.')""")
                .param("id", id).update();
        db.sql("select seed_process_templates(:id)").param("id", id).query().listOfRows();
        UUID role = db.sql("select id from role where name = :name").param("name", RoleTemplates.ADMIN).query(UUID.class).single();
        String token = invitations.invite(id, adminEmail, adminName, role, new UUID[0], new UUID[0]);
        audit.write(id, actor.userId(), actor.name(), "COMPANY_CREATED", "COMPANY", id, Map.of("name", name));
        return new CompanyController.Created(id, token);
    }
}
