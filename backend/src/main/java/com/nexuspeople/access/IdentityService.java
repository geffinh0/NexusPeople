package com.nexuspeople.access;

import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Ponto de encaixe para login corporativo (Microsoft 365). Nenhum endpoint chama esta classe ainda; o que falta está em
 * {@code docs/login-microsoft-365.md}. Regras que quem ligar o login precisa manter:
 *
 * <ul>
 *   <li>só chega aqui uma identidade cujo token já foi validado (assinatura, emissor, destinatário, validade e nonce);</li>
 *   <li>só entra quem já tem a conta ligada. E-mail igual não basta: ele pode ser alterado no diretório de origem;</li>
 *   <li>a ligação é feita por quem já provou ser o dono da conta: dentro de uma sessão ou com o convite em mãos;</li>
 *   <li>administrador geral da plataforma entra só com senha.</li>
 * </ul>
 */
@Service
public class IdentityService {
    public enum Provider { MICROSOFT }

    /**
     * @param directory o diretório da empresa (declaração {@code tid})
     * @param subject   a pessoa no diretório (declaração {@code oid})
     */
    public record External(Provider provider, String directory, String subject) {
        public External {
            if (provider == null || directory == null || directory.isBlank() || subject == null || subject.isBlank()) throw new IllegalArgumentException("identidade incompleta");
        }
    }

    private final JdbcClient db;
    private final SessionService sessions;
    private final Audit audit;

    IdentityService(JdbcClient db, SessionService sessions, Audit audit) {
        this.db = db;
        this.sessions = sessions;
        this.audit = audit;
    }

    /** Abre uma sessão igual à do login por senha. Vazio quando a conta não está ligada a ninguém que possa entrar. */
    @Transactional
    public Optional<String> open(External who) {
        return db.sql("select u.id, u.email, u.password_hash, u.platform_admin from user_identity i join app_user u on u.id = i.user_id"
                        + " where i.provider = :provider and i.directory = :directory and i.subject = :subject and not u.platform_admin")
                .param("provider", who.provider().name()).param("directory", who.directory()).param("subject", who.subject()).query(SessionService.Account.class).optional()
                .flatMap(account -> sessions.openIfMember(account, who.provider().name()));
    }

    /** Liga a conta externa a quem está na sessão. */
    @Transactional
    public void link(External who) {
        var me = Actor.require();
        if (me.platformAdmin()) throw ApiException.forbidden("Administrador geral entra só com senha.");
        attach(me.userId(), who);
        audit.record("LOGIN_LINKED", null, null, Map.of("method", who.provider()));
    }

    /** Desfaz a ligação e encerra as sessões abertas por ela. */
    @Transactional
    public void unlink(Provider provider) {
        UUID me = Actor.require().userId();
        if (db.sql("select password_hash is null from app_user where id = :id").param("id", me).query(Boolean.class).single())
            throw ApiException.conflict("Esta é a sua única forma de entrar.");
        if (db.sql("delete from user_identity where provider = :provider and user_id = :user").param("provider", provider.name()).param("user", me).update() == 0) return;
        db.sql("delete from user_session where user_id = :user and method = :provider").param("user", me).param("provider", provider.name()).update();
        audit.record("LOGIN_UNLINKED", null, null, Map.of("method", provider));
    }

    void attach(UUID user, External who) {
        try {
            db.sql("insert into user_identity (provider, directory, subject, user_id) values (:provider, :directory, :subject, :user)")
                    .param("provider", who.provider().name()).param("directory", who.directory()).param("subject", who.subject()).param("user", user).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("Esta conta já está ligada a um usuário, ou você já ligou outra.");
        }
    }
}
