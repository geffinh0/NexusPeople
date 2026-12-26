package com.nexuspeople.access;

import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import com.nexuspeople.shared.Mailer;
import com.nexuspeople.shared.TenantScope;
import com.nexuspeople.shared.Vault;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

/**
 * Nova senha por link de uso único. Quem tem o link entra na conta inteira, então ele só aparece na tela para quem administra
 * quando a pessoa não participa de nenhuma outra empresa; com servidor de e-mail, vai apenas para o endereço dela.
 */
@Service
public class PasswordResetService {
    private static final int BY_ADMIN_HOURS = 24, BY_EMAIL_HOURS = 1;

    /** @param token nulo quando o link foi só por e-mail */
    record Link(String token, boolean emailed) {}
    record Preview(String email) {}

    private final JdbcClient db;
    private final TenantScope scope;
    private final SessionService sessions;
    private final PasswordEncoder passwords;
    private final Audit audit;
    private final Mailer mailer;
    private final ApplicationEventPublisher events;

    PasswordResetService(JdbcClient db, TenantScope scope, SessionService sessions, PasswordEncoder passwords, Audit audit, Mailer mailer, ApplicationEventPublisher events) {
        this.db = db;
        this.scope = scope;
        this.sessions = sessions;
        this.passwords = passwords;
        this.audit = audit;
        this.mailer = mailer;
        this.events = events;
    }

    /** "Esqueci a senha", na entrada. Nunca revela se a conta existe. */
    @Transactional
    public void ask(String rawEmail) {
        if (!mailer.enabled()) throw ApiException.conflict("Peça um link de nova senha a quem administra o sistema.");
        String email = SessionService.normalizeEmail(rawEmail), counter = "nova-senha:" + email;
        sessions.assertNotThrottled(counter);
        sessions.recordFailure(counter);
        sessions.findAccount(email).filter(a -> a.passwordHash() != null).ifPresent(account -> {
            // Pedidos seguidos não enchem a caixa da pessoa nem derrubam o link que acabou de sair.
            if (db.sql("select exists (select 1 from password_reset where user_id = :id and created_at > now() - interval '3 minutes')").param("id", account.id()).query(Boolean.class).single()) return;
            scope.enter(account.id(), null, false);
            if (!account.platformAdmin() && sessions.memberships(account.id()).isEmpty()) return;
            email(account.email(), issue(account.id(), BY_EMAIL_HOURS), BY_EMAIL_HOURS);
            sessions.auditEverywhere(account, "PASSWORD_LINK_ASKED");
        });
    }

    /** A pedido de quem administra a empresa, que já conferiu se pode administrar esta pessoa. */
    @Transactional
    Link issueFor(UUID userId) {
        var account = account(userId);
        boolean elsewhere = account.platformAdmin() || inContextOf(account, () -> sessions.memberships(userId).size() > 1);
        if (elsewhere && !mailer.enabled())
            throw ApiException.conflict("O acesso desta pessoa vai além desta empresa, então o link não pode aparecer aqui. Peça ao administrador da plataforma.");
        return deliver(account);
    }

    /** Pelo administrador da plataforma, por exemplo quando a única pessoa que administra uma empresa perdeu a senha. */
    @Transactional
    Link issueByPlatform(String rawEmail) {
        var account = sessions.findAccount(SessionService.normalizeEmail(rawEmail)).orElseThrow(() -> ApiException.invalid("Nenhuma conta usa este e-mail."));
        if (account.platformAdmin()) throw ApiException.forbidden("A senha de quem administra a plataforma só pode ser trocada pela própria pessoa.");
        var link = deliver(account);
        inContextOf(account, () -> { sessions.auditEverywhere(account, "PASSWORD_LINK_BY_PLATFORM"); return null; });
        return link;
    }

    private Link deliver(SessionService.Account account) {
        if (account.passwordHash() == null) throw ApiException.conflict("Esta conta não usa senha.");
        String token = issue(account.id(), BY_ADMIN_HOURS);
        if (!mailer.enabled()) return new Link(token, false);
        email(account.email(), token, BY_ADMIN_HOURS);
        return new Link(null, true);
    }

    private String issue(UUID userId, int hours) {
        String token = Vault.newToken();
        db.sql("delete from password_reset where user_id = :id or expires_at < now()").param("id", userId).update();
        db.sql("insert into password_reset (token_hash, user_id, expires_at) values (:hash, :id, now() + make_interval(hours => :hours))")
                .param("hash", Vault.sha256(token)).param("id", userId).param("hours", hours).update();
        return token;
    }

    private void email(String address, String token, int hours) { events.publishEvent(new InvitationMailer.Reset(address, token, hours)); }

    @Transactional
    public Preview preview(String token) { return new Preview(find(token).email()); }

    /** Troca a senha e encerra todas as sessões; a pessoa entra em seguida com a senha nova. */
    @Transactional
    public void accept(String token, String password) {
        var account = find(token);
        SessionService.checkPasswordRules(password);
        db.sql("update app_user set password_hash = :hash where id = :id").param("hash", passwords.encode(password)).param("id", account.id()).update();
        db.sql("delete from password_reset where user_id = :id").param("id", account.id()).update();
        db.sql("delete from user_session where user_id = :id").param("id", account.id()).update();
        db.sql("delete from login_failure where email = :email").param("email", Vault.sha256(account.email())).update();
        sessions.auditEverywhere(account, "PASSWORD_RESET");
    }

    private SessionService.Account find(String token) {
        return account(db.sql("select user_id from password_reset where token_hash = :hash and expires_at > now() for update").param("hash", Vault.sha256(token)).query(UUID.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.GONE, "Este link não vale mais. Peça um novo.")));
    }

    private SessionService.Account account(UUID id) {
        return db.sql("select id, email, password_hash, platform_admin from app_user where id = :id").param("id", id).query(SessionService.Account.class).single();
    }

    /** Consulta as empresas da outra pessoa e volta ao contexto de quem está agindo. */
    private <T> T inContextOf(SessionService.Account account, java.util.function.Supplier<T> work) {
        var me = Actor.require();
        scope.enter(account.id(), null, false);
        try {
            return work.get();
        } finally {
            scope.enter(me.userId(), me.tenantId(), me.platformAdmin());
        }
    }
}
