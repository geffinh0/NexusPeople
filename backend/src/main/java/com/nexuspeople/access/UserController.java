package com.nexuspeople.access;

import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import com.nexuspeople.shared.Mailer;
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

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Usuários e perfis da empresa. Regra central: ninguém concede (nem altera em outra pessoa) mais acesso do que tem,
 * e ninguém altera o próprio acesso.
 */
@RestController
@Transactional
public class UserController {
    record Invite(@NotBlank(message = "Informe o e-mail.") @Email(message = "E-mail inválido.") @Size(max = 200) String email,
                  @NotBlank(message = "Informe o nome.") @Size(max = 200) String name,
                  @NotNull(message = "Escolha um perfil.") UUID roleId, List<UUID> departmentIds, List<UUID> unitIds) {}
    record Access(@NotBlank(message = "Informe o nome.") @Size(max = 200) String name,
                  @NotNull(message = "Escolha um perfil.") UUID roleId, List<UUID> departmentIds, List<UUID> unitIds,
                  @NotNull Boolean enabled) {}
    /** @param emailed o convite também foi para o e-mail da pessoa */
    record InviteLink(String token, boolean emailed) {}
    record UserView(UUID id, String email, String name, UUID roleId, String roleName, String status,
                    List<UUID> departmentIds, List<UUID> unitIds, boolean self) {}
    record RoleInput(@NotBlank(message = "Informe o nome do perfil.") @Size(max = 80) String name, @Size(max = 300) String description,
                     @NotNull Set<Permission> permissions) {}
    record RoleView(UUID id, String name, String description, boolean system, Set<Permission> permissions, long users) {}
    record PermissionView(String code, String group, String label) {}
    private record Target(UUID userId, String name, String role, String status, Set<Permission> permissions, List<UUID> departments, List<UUID> units) {}

    private final JdbcClient db;
    private final InvitationService invitations;
    private final Audit audit;
    private final Mailer mailer;
    private final PasswordResetService resets;

    UserController(JdbcClient db, InvitationService invitations, Audit audit, Mailer mailer, PasswordResetService resets) {
        this.db = db;
        this.invitations = invitations;
        this.audit = audit;
        this.mailer = mailer;
        this.resets = resets;
    }

    @GetMapping("/api/users")
    @PreAuthorize("hasAuthority('USERS_VIEW')")
    public List<UserView> list() {
        var me = Actor.require().userId();
        return db.sql("""
                select m.*, u.email, r.name as role_name
                from membership m join app_user u on u.id = m.user_id join role r on r.id = m.role_id
                where m.tenant_id = ctx_tenant() order by lower(m.display_name)""")
                .query((rs, i) -> new UserView(rs.getObject("id", UUID.class), rs.getString("email"), rs.getString("display_name"),
                        rs.getObject("role_id", UUID.class), rs.getString("role_name"), rs.getString("status"),
                        SessionService.uuids(rs.getArray("department_ids")), SessionService.uuids(rs.getArray("unit_ids")),
                        rs.getObject("user_id", UUID.class).equals(me)))
                .list();
    }

    @PostMapping("/api/users")
    @PreAuthorize("hasAuthority('USERS_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public InviteLink invite(@Valid @RequestBody Invite body) {
        var departments = scope("department", body.departmentIds());
        var units = scope("unit", body.unitIds());
        assertCanGrant(rolePermissions(body.roleId()), departments, units);
        String token = invitations.invite(Actor.require().tenantId(), body.email(), body.name().trim(), body.roleId(), departments, units);
        audit.record("USER_INVITED", "USER", null, Map.of("user", body.name().trim(), "email", SessionService.normalizeEmail(body.email()),
                "role", roleName(body.roleId()), "reach", reach(departments, units)));
        return new InviteLink(token, mailer.enabled());
    }

    @PostMapping("/api/users/{id}/invitation")
    @PreAuthorize("hasAuthority('USERS_MANAGE')")
    public InviteLink renewInvitation(@PathVariable UUID id) {
        var target = target(id);
        if (!target.status().equals("INVITED")) throw ApiException.conflict("Esta pessoa já aceitou o convite.");
        audit.record("INVITATION_RENEWED", "USER", id, Map.of("user", target.name()));
        return new InviteLink(invitations.issue(Actor.require().tenantId(), id), mailer.enabled());
    }

    /** Link de uso único para a pessoa criar outra senha. Quem administra nunca escolhe nem vê a senha. */
    @PostMapping("/api/users/{id}/password-link")
    @PreAuthorize("hasAuthority('USERS_MANAGE')")
    public PasswordResetService.Link passwordLink(@PathVariable UUID id) {
        var target = target(id);
        if (!target.status().equals("ACTIVE")) throw ApiException.conflict(target.status().equals("INVITED") ? "Esta pessoa ainda não aceitou o convite. Gere um novo link de convite." : "O acesso desta pessoa está desligado.");
        var link = resets.issueFor(target.userId());
        audit.record("PASSWORD_LINK_ISSUED", "USER", id, Map.of("user", target.name()));
        return link;
    }

    @PutMapping("/api/users/{id}")
    @PreAuthorize("hasAuthority('USERS_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable UUID id, @Valid @RequestBody Access body) {
        var target = target(id);
        var departments = scope("department", body.departmentIds());
        var units = scope("unit", body.unitIds());
        assertCanGrant(rolePermissions(body.roleId()), departments, units);
        // Quem foi convidado e ainda não aceitou continua "convidado"; reativar não pula a etapa do aceite.
        String status = !body.enabled() ? "DISABLED" : db.sql("""
                select case when accepted_at is null then 'INVITED' else 'ACTIVE' end from membership where id = :id""")
                .param("id", id).query(String.class).single();
        db.sql("""
                update membership set display_name = :name, role_id = :role, department_ids = :departments, unit_ids = :units, status = :status
                where id = :id""")
                .param("name", body.name().trim()).param("role", body.roleId()).param("departments", departments)
                .param("units", units).param("status", status).param("id", id).update();
        audit.record("USER_ACCESS_CHANGED", "USER", id, Map.of("user", body.name().trim(),
                "previousRole", target.role(), "role", roleName(body.roleId()), "previousStatus", target.status(), "status", status,
                "previousReach", reach(target.departments().toArray(UUID[]::new), target.units().toArray(UUID[]::new)), "reach", reach(departments, units)));
    }

    @GetMapping("/api/permissions")
    @PreAuthorize("hasAuthority('USERS_VIEW')")
    public List<PermissionView> permissions() {
        return Arrays.stream(Permission.values()).map(p -> new PermissionView(p.name(), p.group, p.label)).toList();
    }

    @GetMapping("/api/roles")
    @PreAuthorize("hasAuthority('USERS_VIEW')")
    public List<RoleView> roles() {
        return db.sql("""
                select r.*, (select count(*) from membership m where m.role_id = r.id) as users
                from role r order by r.system desc, lower(r.name)""")
                .query((rs, i) -> new RoleView(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("description"),
                        rs.getBoolean("system"), SessionService.permissions(rs.getArray("permissions")), rs.getLong("users")))
                .list();
    }

    @PostMapping("/api/roles")
    @PreAuthorize("hasAuthority('ROLES_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public void createRole(@Valid @RequestBody RoleInput body) {
        assertWholeCompany();
        assertHas(body.permissions());
        UUID id = db.sql("""
                insert into role (tenant_id, name, description, permissions) values (ctx_tenant(), :name, :description, :permissions)
                returning id""")
                .param("name", body.name().trim()).param("description", body.description() == null ? "" : body.description().trim())
                .param("permissions", RoleTemplates.names(body.permissions())).query(UUID.class).single();
        audit.record("ROLE_CREATED", "ROLE", id, Map.of("name", body.name(), "permissions", body.permissions()));
    }

    @PutMapping("/api/roles/{id}")
    @PreAuthorize("hasAuthority('ROLES_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateRole(@PathVariable UUID id, @Valid @RequestBody RoleInput body) {
        var before = editableRole(id);
        assertHas(body.permissions());
        db.sql("update role set name = :name, description = :description, permissions = :permissions where id = :id")
                .param("name", body.name().trim()).param("description", body.description() == null ? "" : body.description().trim())
                .param("permissions", RoleTemplates.names(body.permissions())).param("id", id).update();
        audit.record("ROLE_CHANGED", "ROLE", id, Map.of("name", body.name(), "before", before, "after", body.permissions()));
    }

    @DeleteMapping("/api/roles/{id}")
    @PreAuthorize("hasAuthority('ROLES_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRole(@PathVariable UUID id) {
        editableRole(id);
        if (db.sql("select exists (select 1 from membership where role_id = :id)").param("id", id).query(Boolean.class).single())
            throw ApiException.conflict("Há usuários com este perfil. Troque o perfil deles antes de excluir.");
        String name = roleName(id);
        db.sql("delete from role where id = :id").param("id", id).update();
        audit.record("ROLE_DELETED", "ROLE", id, Map.of("name", name));
    }

    private Set<Permission> editableRole(UUID id) {
        assertWholeCompany();
        if (db.sql("select system from role where id = :id").param("id", id).query(Boolean.class).optional().orElseThrow(ApiException::notFound))
            throw ApiException.conflict("Os perfis padrão não podem ser alterados. Crie um perfil próprio.");
        var permissions = rolePermissions(id);
        assertHas(permissions);
        // Editar o próprio perfil seria alterar o próprio acesso.
        if (db.sql("select exists (select 1 from membership where role_id = :id and user_id = ctx_user() and tenant_id = ctx_tenant())")
                .param("id", id).query(Boolean.class).single())
            throw ApiException.forbidden("Você não pode alterar o perfil que você mesmo usa.");
        return permissions;
    }

    private Target target(UUID id) {
        var target = db.sql("""
                select m.user_id, m.display_name, r.name as role_name, m.status, r.permissions, m.department_ids, m.unit_ids from membership m join role r on r.id = m.role_id
                where m.id = :id and m.tenant_id = ctx_tenant() for update of m""").param("id", id)
                .query((rs, i) -> new Target(rs.getObject("user_id", UUID.class), rs.getString("display_name"), rs.getString("role_name"), rs.getString("status"),
                        SessionService.permissions(rs.getArray("permissions")),
                        SessionService.uuids(rs.getArray("department_ids")), SessionService.uuids(rs.getArray("unit_ids"))))
                .optional().orElseThrow(ApiException::notFound);
        if (target.userId().equals(Actor.require().userId())) throw ApiException.forbidden("Você não pode alterar o seu próprio acesso.");
        assertCanGrant(target.permissions(), target.departments().toArray(UUID[]::new), target.units().toArray(UUID[]::new));
        return target;
    }

    private Set<Permission> rolePermissions(UUID id) {
        return db.sql("select permissions from role where id = :id").param("id", id)
                .query((rs, i) -> SessionService.permissions(rs.getArray("permissions"))).optional()
                .orElseThrow(() -> ApiException.invalid("Perfil não encontrado."));
    }

    private String roleName(UUID id) { return db.sql("select name from role where id = :id").param("id", id).query(String.class).single(); }

    /** Nomes dos departamentos e unidades a que o acesso se limita. */
    private String reach(UUID[] departments, UUID[] units) {
        if (departments.length + units.length == 0) return "toda a empresa";
        return String.join(", ", db.sql("select name from department where id = any(:d) union all select name from unit where id = any(:u) order by 1")
                .param("d", departments).param("u", units).query(String.class).list());
    }

    /** Um perfil vale para a empresa toda, então quem só administra uma parte dela não mexe em perfis. */
    private static void assertWholeCompany() {
        var me = Actor.require();
        if (!me.departmentIds().isEmpty() || !me.unitIds().isEmpty())
            throw ApiException.forbidden("Perfis valem para a empresa toda; quem tem acesso restrito não pode criar nem alterar.");
    }

    private void assertCanGrant(Set<Permission> permissions, UUID[] departments, UUID[] units) {
        assertHas(permissions);
        var me = Actor.require();
        if (!within(me.departmentIds(), departments) || !within(me.unitIds(), units))
            throw ApiException.forbidden("O seu acesso é restrito; você só pode administrar acessos dentro dos seus departamentos e unidades.");
    }

    private static boolean within(List<UUID> mine, UUID[] requested) {
        return mine.isEmpty() || (requested.length > 0 && mine.containsAll(List.of(requested)));
    }

    private static void assertHas(Set<Permission> permissions) {
        if (!Actor.require().permissions().containsAll(permissions))
            throw ApiException.forbidden("Este perfil tem permissões que você não possui.");
    }

    /** {@code table} é sempre uma constante deste arquivo. */
    private UUID[] scope(String table, List<UUID> ids) {
        if (ids == null || ids.isEmpty()) return new UUID[0];
        var distinct = ids.stream().distinct().toArray(UUID[]::new);
        long found = db.sql("select count(*) from " + table + " where id = any(:ids)").param("ids", distinct).query(Long.class).single();
        if (found != distinct.length) throw ApiException.invalid("Departamento ou unidade não encontrado.");
        return distinct;
    }
}
