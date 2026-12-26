package com.nexuspeople.access;

import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import com.nexuspeople.shared.TenantScope;
import com.nexuspeople.shared.Vault;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Convites de uso único. Quem convida recebe o link para repassar; com servidor de e-mail configurado, ele também é enviado. */
@Service
public class InvitationService {
    record Preview(String company, String email, String name) {}
    private record Pending(UUID tenantId, UUID membershipId) {}
    private record Invited(UUID userId, String company, String email, String name) {}

    private final JdbcClient db;
    private final TenantScope scope;
    private final SessionService sessions;
    private final PasswordEncoder passwords;
    private final Audit audit;
    private final IdentityService identities;
    private final ApplicationEventPublisher events;

    InvitationService(JdbcClient db, TenantScope scope, SessionService sessions, PasswordEncoder passwords, Audit audit, IdentityService identities,
                      ApplicationEventPublisher events) {
        this.db = db;
        this.scope = scope;
        this.sessions = sessions;
        this.passwords = passwords;
        this.audit = audit;
        this.identities = identities;
        this.events = events;
    }

    /** Cria (ou reaproveita) a conta e o vínculo com a empresa do contexto atual. A resposta é igual nos dois casos. */
    @Transactional
    public String invite(UUID tenantId, String rawEmail, String name, UUID roleId, UUID[] departments, UUID[] units) {
        String email = SessionService.normalizeEmail(rawEmail);
        db.sql("insert into app_user (email) values (:email) on conflict (email) do nothing").param("email", email).update();
        UUID membership = db.sql("""
                insert into membership (tenant_id, user_id, role_id, display_name, department_ids, unit_ids)
                select :tenant, id, :role, :name, :departments, :units from app_user where email = :email
                on conflict (tenant_id, user_id) do nothing returning id""")
                .param("tenant", tenantId).param("role", roleId).param("name", name).param("departments", departments)
                .param("units", units).param("email", email).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.conflict("Esta pessoa já está na lista de usuários da empresa."));
        return issue(tenantId, membership);
    }

    @Transactional
    public String issue(UUID tenantId, UUID membershipId) {
        String token = Vault.newToken();
        db.sql("delete from invitation where membership_id = :m or expires_at < now()").param("m", membershipId).update();
        db.sql("""
                insert into invitation (token_hash, tenant_id, membership_id, expires_at)
                values (:hash, :tenant, :m, now() + interval '7 days')""")
                .param("hash", Vault.sha256(token)).param("tenant", tenantId).param("m", membershipId).update();
        events.publishEvent(db.sql("select u.email, t.name from membership m join app_user u on u.id = m.user_id join tenant t on t.id = m.tenant_id where m.id = :m").param("m", membershipId)
                .query((rs, i) -> new InvitationMailer.Issued(rs.getString(1), rs.getString(2), token)).single());
        return token;
    }

    @Transactional
    public Preview preview(String token) {
        var invited = find(token).invited;
        return new Preview(invited.company(), invited.email(), invited.name());
    }

    /** Vazio quando a conta já existe e a senha informada não é a dela. */
    @Transactional
    public Optional<String> accept(String token, String password) {
        var found = find(token);
        var account = sessions.findAccount(found.invited.email()).orElseThrow();
        if (account.passwordHash() == null) {
            SessionService.checkPasswordRules(password);
            db.sql("update app_user set password_hash = :hash where id = :id")
                    .param("hash", passwords.encode(password)).param("id", account.id()).update();
        } else {
            sessions.assertNotThrottled(account.email());
            if (!sessions.passwordMatches(Optional.of(account), password)) {
                sessions.recordFailure(account.email());
                return Optional.empty();
            }
        }
        return Optional.of(finish(found, account, SessionService.PASSWORD));
    }

    /**
     * Aceite por quem chegou com uma conta externa já validada e o convite em mãos; a conta fica ligada, sem criar senha.
     * Quem já tem senha entra com ela e liga a conta depois, para o convite não servir de atalho a um acesso existente.
     */
    @Transactional
    public String accept(String token, IdentityService.External who) {
        var found = find(token);
        var account = sessions.findAccount(found.invited.email()).orElseThrow();
        if (account.passwordHash() != null || account.platformAdmin()) throw ApiException.conflict("Você já tem uma conta. Aceite o convite com a sua senha.");
        identities.attach(account.id(), who);
        return finish(found, account, who.provider().name());
    }

    private String finish(Found found, SessionService.Account account, String method) {
        db.sql("update membership set status = 'ACTIVE', accepted_at = now() where id = :id").param("id", found.pending.membershipId()).update();
        db.sql("delete from invitation where membership_id = :id").param("id", found.pending.membershipId()).update();
        audit.write(found.pending.tenantId(), account.id(), found.invited.name(), "INVITATION_ACCEPTED", "USER",
                found.pending.membershipId(), Map.of("email", account.email()));
        return sessions.open(account, found.pending.tenantId(), method);
    }

    private record Found(Pending pending, Invited invited) {}

    private Found find(String token) {
        var expired = new ApiException(HttpStatus.GONE, "Este convite não vale mais. Peça um novo a quem administra o sistema.");
        var pending = db.sql("""
                select tenant_id, membership_id from invitation where token_hash = :hash and expires_at > now() for update""")
                .param("hash", Vault.sha256(token)).query(Pending.class).optional().orElseThrow(() -> expired);
        scope.enter(null, pending.tenantId(), false);
        var invited = db.sql("""
                select m.user_id, t.name as company, u.email, m.display_name as name
                from membership m join tenant t on t.id = m.tenant_id join app_user u on u.id = m.user_id
                where m.id = :id and m.status = 'INVITED' and t.active""")
                .param("id", pending.membershipId()).query(Invited.class).optional().orElseThrow(() -> expired);
        return new Found(pending, invited);
    }
}
