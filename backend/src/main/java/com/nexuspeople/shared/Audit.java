package com.nexuspeople.shared;

import com.nexuspeople.access.Actor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

/** Trilha de auditoria. Grava na mesma transação da operação: ou as duas acontecem, ou nenhuma. */
@Component
public class Audit {
    private final JdbcClient db;
    private final ObjectMapper json;

    public Audit(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    /** Títulos e nomes são texto livre: o que parecer CPF ou valor em reais não fica guardado em uma trilha que ninguém apaga. */
    private static String mask(String detail) {
        return detail.replaceAll("(?<!\\w)\\d{3}\\.?\\d{3}\\.?\\d{3}-?\\d{2}(?!\\w)", "•••").replaceAll("(?i)R\\$\\s?\\d[\\d.,]*", "R\\$ •••");
    }

    /** Nunca inclua valores sensíveis em {@code detail}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String action, String entityType, UUID entityId, Map<String, ?> detail) {
        var actor = Actor.current();
        write(actor.map(Actor::tenantId).orElse(null), actor.map(Actor::userId).orElse(null),
                // Uma rotina age com o acesso da pessoa, mas não é ela.
                actor.map(a -> Actor.isRoutine() ? a.name() + " (automático)" : a.name()).orElse(null), action, entityType, entityId, detail);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void write(UUID tenantId, UUID actorId, String actorName, String action, String entityType, UUID entityId,
                      Map<String, ?> detail) {
        db.sql("""
                insert into audit_log (tenant_id, actor_id, actor_name, action, entity_type, entity_id, detail, ip)
                values (:tenant, :actor, :name, :action, :type, :entity, cast(:detail as jsonb), :ip)""")
                .param("tenant", tenantId, java.sql.Types.OTHER).param("actor", actorId, java.sql.Types.OTHER)
                .param("name", actorName).param("action", action).param("type", entityType)
                .param("entity", entityId, java.sql.Types.OTHER)
                .param("detail", mask(json.writeValueAsString(detail))).param("ip", clientIp())
                .update();
    }

    public static String clientIp() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a
                ? a.getRequest().getRemoteAddr() : null;
    }
}
