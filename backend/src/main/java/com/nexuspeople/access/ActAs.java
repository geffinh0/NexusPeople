package com.nexuspeople.access;

import com.nexuspeople.shared.ApiException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Executa uma rotina agendada com o acesso que uma pessoa tem neste momento: a automação nunca pode mais do que ela. */
@Component
public class ActAs {
    private final SessionService sessions;

    ActAs(SessionService sessions) { this.sessions = sessions; }

    public void run(UUID tenantId, UUID userId, Runnable work) {
        var actor = sessions.actor(userId, tenantId)
                .orElseThrow(() -> ApiException.forbidden("Quem configurou isto não tem mais acesso à empresa."));
        var context = SecurityContextHolder.createEmptyContext();
        var authentication = UsernamePasswordAuthenticationToken.authenticated(actor, null, actor.authorities());
        authentication.setDetails(Actor.ROUTINE);
        context.setAuthentication(authentication);
        var previous = SecurityContextHolder.getContext();
        SecurityContextHolder.setContext(context);
        try {
            work.run();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }
}
