package com.nexuspeople.access;

import com.nexuspeople.shared.Mailer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Envia por e-mail o convite e o link de nova senha, quando há servidor. Quem convida continua recebendo o link, então uma falha aqui não impede nada. */
@Component
class InvitationMailer {
    private static final Logger log = LoggerFactory.getLogger(InvitationMailer.class);

    record Issued(String email, String company, String token) {
        @Override public String toString() { return "Issued"; }
    }

    record Reset(String email, String token, int hours) {
        @Override public String toString() { return "Reset"; }
    }

    private final Mailer mailer;

    InvitationMailer(Mailer mailer) { this.mailer = mailer; }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void issued(Issued invitation) {
        send("Convite", invitation.email(), "Convite para o NEXUS PEOPLE", "Você recebeu acesso a " + invitation.company() + " no NEXUS PEOPLE.\n\nPara entrar, abra este endereço em até 7 dias. Ele serve uma única vez e é só seu:\n"
                + mailer.link("/convite#" + invitation.token()) + "\n\nSe você não esperava este convite, ignore esta mensagem.\n");
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void reset(Reset reset) {
        send("Link de senha", reset.email(), "Nova senha do NEXUS PEOPLE", "Para criar uma nova senha, abra este endereço em até " + (reset.hours() == 1 ? "1 hora" : reset.hours() + " horas")
                + ". Ele serve uma única vez e é só seu:\n" + mailer.link("/senha#" + reset.token())
                + "\n\nSe você não pediu isto, ignore esta mensagem: a sua senha continua a mesma.\n");
    }

    private void send(String what, String to, String subject, String body) {
        if (mailer.enabled()) Thread.startVirtualThread(() -> {
            try {
                if (!mailer.send(to, subject, body)) log.warn("{}: o servidor de e-mail recusou o endereço", what);
            } catch (Mailer.Unavailable e) {
                log.warn("{} não enviado por e-mail: {}", what, e.getCause().getClass().getSimpleName());
            }
        });
    }
}
