package com.nexuspeople.shared;

import com.nexuspeople.access.Actor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.sql.DataSource;
import java.util.UUID;

/**
 * Toda transação começa com o contexto da sessão autenticada. Consultas fora de transação não têm contexto e,
 * por causa do RLS, não retornam dados de empresa alguma.
 */
@Component("transactionManager")
class TenantTransactionManager extends JdbcTransactionManager {
    /** Identifica um envio do formulário; quem não recebeu a resposta reenvia com a mesma chave. */
    static final String KEY = "Idempotency-Key";
    private static final String CLAIMED = TenantTransactionManager.class.getName() + ".claimed";
    private final transient TenantScope scope;
    private final transient JdbcClient db;

    TenantTransactionManager(DataSource dataSource) {
        super(dataSource);
        this.db = JdbcClient.create(dataSource);
        this.scope = new TenantScope(db);
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        super.doBegin(transaction, definition);
        try {
            Actor.current().ifPresent(a -> {
                scope.enter(a.userId(), a.tenantId(), a.platformAdmin());
                if (!definition.isReadOnly()) claimKey();
            });
        } catch (RuntimeException e) {
            doCleanupAfterCompletion(transaction);
            throw e;
        }
    }

    /** A chave é gravada na mesma transação da operação: se ela for desfeita, a chave também é, e o reenvio vale. */
    private void claimKey() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request) || request.getAttribute(CLAIMED, RequestAttributes.SCOPE_REQUEST) != null) return;
        String raw = request.getRequest().getHeader(KEY);
        if (raw == null) return;
        UUID key;
        try {
            key = UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw ApiException.invalid("Identificação do envio inválida.");
        }
        request.setAttribute(CLAIMED, true, RequestAttributes.SCOPE_REQUEST);
        db.sql("delete from request_key where user_id = ctx_user() and at < now() - interval '1 day'").update();
        if (db.sql("insert into request_key (user_id, key) values (ctx_user(), :key) on conflict do nothing").param("key", key).update() == 0)
            throw ApiException.conflict("O envio anterior já tinha sido gravado; só a resposta não chegou. Confira antes de enviar de novo.");
    }
}
