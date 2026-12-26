package com.nexuspeople.recruiting;

import com.nexuspeople.shared.Mailer;
import com.nexuspeople.shared.TenantScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

/** Envia as mensagens a candidatos depois de gravadas. O resultado de cada uma aparece na conversa; nada é reenviado sozinho. */
@Component
class CandidateMailer {
    private static final Logger log = LoggerFactory.getLogger(CandidateMailer.class);

    /** @param events mensagens gravadas na conversa, ainda por enviar; @param replyTo endereço de quem escreveu */
    record Written(UUID tenantId, List<Long> events, String replyTo) {
        @Override public String toString() { return "Written"; }
    }
    private record Letter(String email, String subject, String body, String company, String vacancy) {}

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final TenantScope scope;
    private final Mailer mailer;

    CandidateMailer(JdbcClient db, TransactionTemplate tx, TenantScope scope, Mailer mailer) {
        this.db = db;
        this.tx = tx;
        this.scope = scope;
        this.mailer = mailer;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void written(Written written) {
        Thread.startVirtualThread(() -> {
            boolean down = false;
            for (long event : written.events()) {
                String result = down ? "FAILED" : send(written, event);
                down = result.equals("FAILED"); // servidor fora do ar: não insiste com os demais
                in(written.tenantId(), () -> db.sql("update candidate_event set delivery = :result where id = :id").param("result", result).param("id", event).update());
            }
        });
    }

    private String send(Written written, long event) {
        var letter = in(written.tenantId(), () -> db.sql("""
                select c.email, e.subject, e.body, t.name as company, v.title as vacancy from candidate_event e join candidate c on c.id = e.candidate_id
                join vacancy v on v.id = c.vacancy_id join tenant t on t.id = c.tenant_id where e.id = :id and c.email is not null""").param("id", event).query(Letter.class).optional());
        if (letter.isEmpty()) return "REFUSED";
        var l = letter.get();
        try {
            return mailer.send(l.email(), l.subject(), l.body() + "\n\n--\n" + l.company() + ", sobre a vaga " + l.vacancy() + ".\nResponda a este e-mail para falar com quem enviou.\n", written.replyTo()) ? "SENT" : "REFUSED";
        } catch (Mailer.Unavailable e) {
            log.warn("Mensagem a candidato não enviada: {}", e.getCause().getClass().getSimpleName());
            return "FAILED";
        }
    }

    private <T> T in(UUID tenant, java.util.function.Supplier<T> work) {
        return tx.execute(t -> {
            scope.enter(null, tenant, false);
            return work.get();
        });
    }
}
