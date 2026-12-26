package com.nexuspeople.shared;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Define, para a transação corrente, quem está agindo e em qual empresa. As políticas RLS leem estes valores. */
@Component
public class TenantScope {
    private final JdbcClient db;

    public TenantScope(JdbcClient db) { this.db = db; }

    /** Só é necessário chamar em fluxos sem sessão (login, convite) ou ao criar uma empresa. */
    public void enter(UUID userId, UUID tenantId, boolean platform) {
        db.sql("""
                select set_config('app.user_id', :user, true), set_config('app.tenant_id', :tenant, true),
                       set_config('app.platform', :platform, true)""")
                .param("user", userId == null ? "" : userId.toString())
                .param("tenant", tenantId == null ? "" : tenantId.toString())
                .param("platform", platform ? "on" : "")
                .query().listOfRows();
    }
}
