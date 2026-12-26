package com.nexuspeople.access;

import com.nexuspeople.shared.Mailer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Envia o convite por e-mail, quando há servidor. Quem convida continua recebendo o link, então uma falha aqui não impede nada. */
@Component
class InvitationMailer {
    private static final Logger log = LoggerFactory.getLogger(InvitationMailer.class);

    record Issued(String email, String company, String token) {
        @Override public String toString() { return "Issued"; }
    }

    private final Mailer mailer;

    InvitationMailer(Mailer mailer) { this.mailer = mailer; }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void issued(Issued invitation) {
        if (mailer.enabled()) Thread.startVirtualThread(() -> {
            try {
                if (!mailer.send(invitation.email(), "Convite para o NEXUS PEOPLE", "Você recebeu acesso a " + invitation.company() + " no NEXUS PEOPLE.\n\nPara entrar, abra este endereço em até 7 dias. Ele serve uma única vez e é só seu:\n"
                        + mailer.link("/convite#" + invitation.token()) + "\n\nSe você não esperava este convite, ignore esta mensagem.\n")) log.warn("O servidor de e-mail recusou o endereço de um convite");
            } catch (Mailer.Unavailable e) {
                log.warn("Convite não enviado por e-mail: {}", e.getCause().getClass().getSimpleName());
            }
        });
    }
}
