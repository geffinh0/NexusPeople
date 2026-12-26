package com.nexuspeople.shared;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Impede a aplicação de subir com um usuário de banco que ignore o RLS (superusuário, BYPASSRLS ou dono das tabelas). */
@Component
@Order(0)
class IsolationGuard implements ApplicationRunner {
    private final JdbcClient db;

    IsolationGuard(JdbcClient db) { this.db = db; }

    @Override
    public void run(ApplicationArguments args) {
        boolean bypasses = db.sql("""
                select r.rolsuper or r.rolbypassrls or exists (
                    select 1 from pg_tables where schemaname = 'public' and tableowner = current_user)
                from pg_roles r where r.rolname = current_user""").query(Boolean.class).single();
        if (bypasses) throw new IllegalStateException(
                "O usuário do banco usado pela aplicação ignora o isolamento entre empresas. Use o papel nexus_app.");
    }
}
