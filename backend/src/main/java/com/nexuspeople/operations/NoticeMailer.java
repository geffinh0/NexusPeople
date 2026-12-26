package com.nexuspeople.operations;

import com.nexuspeople.access.ActAs;
import com.nexuspeople.access.Actor;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Mailer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Leva os avisos ainda não lidos para o e-mail, na frequência que cada pessoa escolheu. O texto do aviso não traz nome de colaborador. */
@Component
public class NoticeMailer {
    private static final Logger log = LoggerFactory.getLogger(NoticeMailer.class);
    private static final int MAX_LINES = 30;

    private record Recipient(UUID tenantId, UUID userId) {}
    private record Notice(long id, String text, String link) {}
    private record Batch(String company, LocalDate before, List<Notice> notices) {}

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final ActAs actAs;
    private final Mailer mailer;

    NoticeMailer(JdbcClient db, TransactionTemplate tx, ActAs actAs, Mailer mailer) {
        this.db = db;
        this.tx = tx;
        this.actAs = actAs;
        this.mailer = mailer;
    }

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    public void run() {
        if (!mailer.enabled()) return;
        var down = new AtomicBoolean();
        for (var r : tx.execute(t -> db.sql("select tenant_id, user_id from people_to_email()").query(Recipient.class).list())) {
            try {
                actAs.run(r.tenantId(), r.userId(), () -> down.set(!deliver()));
            } catch (ApiException e) {
                continue; // perdeu o acesso entre a lista e o envio
            }
            if (down.get()) return; // o servidor de e-mail não respondeu; a próxima rodada tenta de novo
        }
    }

    /** Marca antes de enviar, para nunca repetir; se o servidor falhar, desfaz. */
    private boolean deliver() {
        var batch = tx.execute(t -> {
            var notices = db.sql("update notification set emailed_at = now() where user_id = ctx_user() and emailed_at is null and read_at is null and created_at > now() - interval '3 days' returning id, text, link")
                    .query(Notice.class).list().stream().sorted(java.util.Comparator.comparingLong(Notice::id)).toList();
            var before = db.sql("select emailed_on from membership where tenant_id = ctx_tenant() and user_id = ctx_user()").query((rs, i) -> new LocalDate[]{rs.getObject(1, LocalDate.class)}).single()[0];
            db.sql("update membership set emailed_on = brazil_today() where tenant_id = ctx_tenant() and user_id = ctx_user()").update();
            return new Batch(db.sql("select name from tenant where id = ctx_tenant()").query(String.class).single(), before, notices);
        });
        if (batch.notices().isEmpty()) return true;
        var body = new StringBuilder("Avisos em ").append(batch.company()).append(":\n\n");
        batch.notices().stream().limit(MAX_LINES).forEach(n -> body.append("- ").append(n.text().replaceAll("[\\p{Cntrl}\\s]+", " ")).append("\n  ").append(mailer.link(n.link())).append("\n\n"));
        int more = batch.notices().size() - MAX_LINES;
        if (more > 0) body.append("E mais ").append(more).append(".\n\n");
        body.append("Para mudar a frequência destes e-mails: ").append(mailer.link("/conta")).append('\n');
        int count = batch.notices().size();
        try {
            if (!mailer.send(Actor.require().email(), (count == 1 ? "1 aviso" : count + " avisos") + " no NEXUS PEOPLE", body.toString()))
                log.warn("O servidor de e-mail recusou o endereço do usuário {}", Actor.require().userId());
            return true;
        } catch (Mailer.Unavailable e) {
            log.warn("E-mail não enviado: {}", e.getCause().getClass().getSimpleName());
            tx.executeWithoutResult(t -> {
                db.sql("update notification set emailed_at = null where id = any(:ids)").param("ids", batch.notices().stream().map(Notice::id).toArray(Long[]::new)).update();
                db.sql("update membership set emailed_on = :before where tenant_id = ctx_tenant() and user_id = ctx_user()").param("before", batch.before(), java.sql.Types.DATE).update();
            });
            return false;
        }
    }
}
