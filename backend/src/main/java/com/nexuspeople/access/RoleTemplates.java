package com.nexuspeople.access;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.nexuspeople.access.Permission.*;

/** Perfis padrão criados junto com cada empresa. São somente leitura; para variar, cria-se um perfil próprio. */
@Component
public class RoleTemplates {
    public static final String ADMIN = "Administrador da empresa";

    private record Template(String name, String description, Set<Permission> permissions) {}

    private static final List<Template> TEMPLATES = List.of(
            new Template(ADMIN, "Acesso completo à empresa.", EnumSet.allOf(Permission.class)),
            new Template("RH", "Gestão de pessoas e da estrutura da empresa.",
                    EnumSet.of(PEOPLE_VIEW, PEOPLE_EDIT, PEOPLE_RESOLVE, PEOPLE_SENSITIVE, PAYROLL_TOTALS, DOCUMENTS_VIEW, DOCUMENTS_ATTACH, DOCUMENTS_MANAGE, DOCUMENTS_RESTRICTED, SOURCES_VIEW, IMPORTS_RUN, REPORTS_EXPORT, VIEWS_SHARE, TASKS_USE, TASKS_MANAGE, APPROVALS_DECIDE, RECRUITING_MANAGE, RECRUITING_DELETE, AUTOMATIONS_MANAGE, ASSISTANT_USE, ORG_MANAGE, USERS_VIEW)),
            new Template("Departamento Pessoal", "Dados trabalhistas e fontes de dados.",
                    EnumSet.of(PEOPLE_VIEW, PEOPLE_EDIT, PEOPLE_RESOLVE, PEOPLE_SENSITIVE, PAYROLL_TOTALS, DOCUMENTS_VIEW, DOCUMENTS_ATTACH, DOCUMENTS_MANAGE, DOCUMENTS_RESTRICTED, SOURCES_VIEW, SOURCES_MANAGE, IMPORTS_RUN, REPORTS_EXPORT, VIEWS_SHARE, TASKS_USE, TASKS_MANAGE, APPROVALS_DECIDE, AUTOMATIONS_MANAGE, ASSISTANT_USE)),
            new Template("Gestor", "Consulta à equipe. Combine com restrição por departamento ou unidade.", EnumSet.of(PEOPLE_VIEW, TASKS_USE, APPROVALS_DECIDE, ASSISTANT_USE, RECRUITING_TAKE_PART)),
            new Template("Analista", "Alimentação e atualização de cadastros.", EnumSet.of(PEOPLE_VIEW, PEOPLE_EDIT, SOURCES_VIEW, TASKS_USE)),
            new Template("Auditor", "Consulta geral e trilha de auditoria.",
                    EnumSet.of(PEOPLE_VIEW, SOURCES_VIEW, USERS_VIEW, AUDIT_VIEW, PRIVACY_VIEW)),
            new Template("Encarregado de dados", "Pedidos de titulares, prazos de guarda e auditoria (LGPD).",
                    EnumSet.of(PEOPLE_VIEW, PEOPLE_SENSITIVE, TASKS_USE, AUDIT_VIEW, PRIVACY_VIEW, PRIVACY_MANAGE, PRIVACY_ERASE)),
            new Template("Diretoria", "Números, relatórios e custo total, sem CPF nem salário de ninguém.",
                    EnumSet.of(PEOPLE_VIEW, PAYROLL_TOTALS, REPORTS_EXPORT, TASKS_USE, APPROVALS_DECIDE, ASSISTANT_USE, RECRUITING_TAKE_PART)),
            new Template("Consulta", "Somente leitura de colaboradores.", EnumSet.of(PEOPLE_VIEW)));

    private final JdbcClient db;

    RoleTemplates(JdbcClient db) { this.db = db; }

    public void createFor(UUID tenantId) {
        for (var t : TEMPLATES) {
            db.sql("insert into role (tenant_id, name, description, system, permissions) values (:tenant, :name, :description, true, :permissions)")
                    .param("tenant", tenantId).param("name", t.name()).param("description", t.description())
                    .param("permissions", names(t.permissions())).update();
        }
    }

    static String[] names(Set<Permission> permissions) {
        return permissions.stream().map(Enum::name).sorted().toArray(String[]::new);
    }
}
