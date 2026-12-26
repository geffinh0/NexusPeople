package com.nexuspeople.access;

import com.nexuspeople.shared.NexusProperties;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Cria o primeiro administrador geral. Só age enquanto não existir nenhum. */
@Component
@Order(1)
class PlatformBootstrap implements ApplicationRunner {
    private final JdbcClient db;
    private final PasswordEncoder passwords;
    private final NexusProperties properties;

    PlatformBootstrap(JdbcClient db, PasswordEncoder passwords, NexusProperties properties) {
        this.db = db;
        this.passwords = passwords;
        this.properties = properties;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (db.sql("select exists (select 1 from app_user where platform_admin)").query(Boolean.class).single()) return;
        var log = LoggerFactory.getLogger(getClass());
        var b = properties.bootstrap();
        if (b == null || b.email() == null || b.email().isBlank() || b.password() == null || b.password().isBlank()) {
            log.warn("Nenhum administrador geral cadastrado. Defina NEXUS_BOOTSTRAP_EMAIL e NEXUS_BOOTSTRAP_PASSWORD e reinicie.");
            return;
        }
        SessionService.checkPasswordRules(b.password());
        db.sql("insert into app_user (email, password_hash, platform_admin) values (:email, :hash, true)")
                .param("email", SessionService.normalizeEmail(b.email())).param("hash", passwords.encode(b.password())).update();
        log.info("Administrador geral criado. A senha inicial já pode ser removida do ambiente.");
    }
}
