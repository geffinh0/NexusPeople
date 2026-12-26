package com.nexuspeople.shared;

import com.nexuspeople.access.Actor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;

import javax.sql.DataSource;

/**
 * Toda transação começa com o contexto da sessão autenticada. Consultas fora de transação não têm contexto e,
 * por causa do RLS, não retornam dados de empresa alguma.
 */
@Component("transactionManager")
class TenantTransactionManager extends JdbcTransactionManager {
    private final transient TenantScope scope;

    TenantTransactionManager(DataSource dataSource) {
        super(dataSource);
        this.scope = new TenantScope(JdbcClient.create(dataSource));
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        super.doBegin(transaction, definition);
        try {
            Actor.current().ifPresent(a -> scope.enter(a.userId(), a.tenantId(), a.platformAdmin()));
        } catch (RuntimeException e) {
            doCleanupAfterCompletion(transaction);
            throw e;
        }
    }
}
