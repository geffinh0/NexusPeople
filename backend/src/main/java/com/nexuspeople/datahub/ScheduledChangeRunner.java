package com.nexuspeople.datahub;

import com.nexuspeople.access.ActAs;
import com.nexuspeople.operations.Notifications;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.TenantScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** No dia marcado, aplica cada mudança na sua própria transação, com o acesso que quem a marcou tem agora. */
@Service
public class ScheduledChangeRunner {
    private static final Logger LOG = LoggerFactory.getLogger(ScheduledChangeRunner.class);

    private record Due(UUID tenantId, UUID id, UUID runAs) {}
    private record Stored(UUID employeeId, UUID sourceId, LocalDate effectiveOn, String content, String situation) {}

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final TenantScope scope;
    private final ActAs actAs;
    private final PeopleController people;
    private final ScheduledChanges changes;
    private final Notifications notifications;

    ScheduledChangeRunner(JdbcClient db, TransactionTemplate tx, TenantScope scope, ActAs actAs, PeopleController people, ScheduledChanges changes, Notifications notifications) {
        this.db = db;
        this.tx = tx;
        this.scope = scope;
        this.actAs = actAs;
        this.people = people;
        this.changes = changes;
        this.notifications = notifications;
    }

    @Scheduled(fixedDelayString = "PT10M", initialDelayString = "PT1M")
    public void run() {
        for (var due : db.sql("select tenant_id, id, run_as from scheduled_changes_due()").query(Due.class).list()) {
            try {
                actAs.run(due.tenantId(), due.runAs(), () -> tx.executeWithoutResult(t -> apply(due.id())));
            } catch (ApiException e) {
                fail(due, e.getMessage());
            } catch (RuntimeException e) {
                LOG.error("Mudança marcada {} falhou: {}", due.id(), e.getClass().getName());
                fail(due, "Erro inesperado. Registre a mudança à mão.");
            }
        }
    }

    private void apply(UUID id) {
        var found = db.sql("select c.employee_id, c.source_id, c.effective_on, c.content, " + PeopleFilter.SITUATION + " as situation from scheduled_change c join employee e on e.id = c.employee_id"
                + " where c.id = :id and c.status = 'PENDING' for update of c").param("id", id).query(Stored.class).optional();
        if (found.isEmpty()) return;
        var c = found.get();
        if (c.situation().equals("TERMINATED") || c.situation().equals("WITHDRAWN")) throw ApiException.conflict("A pessoa não está mais no quadro.");
        var content = changes.open(id, c.content());
        var saved = people.update(c.employeeId(), new PeopleController.Values(c.sourceId(), content.values(), c.effectiveOn(), content.reason()));
        db.sql("update scheduled_change set status = 'APPLIED', finished_at = now() where id = :id").param("id", id).update();
        if (!saved.kept().isEmpty()) notifications.send(List.of(com.nexuspeople.access.Actor.require().userId()), true,
                "A mudança marcada foi registrada, mas continua valendo o valor de outra fonte", "/pessoas/" + c.employeeId(), c.employeeId());
    }

    /** Avisa quem marcou e quem mais cuida dos cadastros: quem marcou pode ter saído. */
    private void fail(Due due, String why) {
        tx.executeWithoutResult(t -> {
            scope.enter(null, due.tenantId(), false);
            db.sql("update scheduled_change set status = 'FAILED', message = :why, finished_at = now() where id = :id and status = 'PENDING' returning employee_id")
                    .param("why", why).param("id", due.id()).query(UUID.class).optional().ifPresent(person -> notifications.send(
                            db.sql("select m.user_id from membership m join role r on r.id = m.role_id where m.status = 'ACTIVE' and 'PEOPLE_EDIT' = any(r.permissions)"
                                    + " and (m.user_id = :who or cardinality(m.department_ids) = 0 and cardinality(m.unit_ids) = 0)").param("who", due.runAs()).query(UUID.class).list(),
                            true, "Uma mudança marcada para " + java.time.format.DateTimeFormatter.ofPattern("dd/MM").format(LocalDate.now(ScheduledChanges.BRAZIL)) + " não pôde ser aplicada", "/pessoas/" + person, person));
        });
    }
}
