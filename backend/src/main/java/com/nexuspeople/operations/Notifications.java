package com.nexuspeople.operations;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.datahub.PeopleFilter;
import com.nexuspeople.shared.Mailer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Avisos dentro da plataforma. Cada pessoa só vê os seus. */
@RestController
@RequestMapping("/api/notifications")
@Transactional
public class Notifications {
    /** @param employee nulo também quando quem lê não pode ver o colaborador */
    record View(long id, String text, String employee, String link, OffsetDateTime createdAt, boolean read) {}
    record Inbox(List<View> items, long unread) {}

    private final JdbcClient db;
    private final Mailer mailer;

    Notifications(JdbcClient db, Mailer mailer) {
        this.db = db;
        this.mailer = mailer;
    }

    /** @param available a instalação tem um servidor de e-mail */
    record EmailChoice(boolean available, EmailMode mode) {}
    record EmailInput(@NotNull EmailMode mode) {}
    enum EmailMode { OFF, DAILY, NOW }

    @GetMapping("/email")
    @PreAuthorize("hasAuthority('MEMBER')")
    @Transactional(readOnly = true)
    public EmailChoice email() {
        return new EmailChoice(mailer.enabled(), EmailMode.valueOf(db.sql("select email_notices from membership where tenant_id = ctx_tenant() and user_id = ctx_user()").query(String.class).single()));
    }

    @PutMapping("/email")
    @PreAuthorize("hasAuthority('MEMBER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void email(@Valid @RequestBody EmailInput body) {
        db.sql("update membership set email_notices = :mode where tenant_id = ctx_tenant() and user_id = ctx_user()").param("mode", body.mode().name()).update();
    }

    @GetMapping
    @PreAuthorize("hasAuthority('MEMBER')")
    @Transactional(readOnly = true)
    public Inbox inbox() {
        var items = db.sql("select n.id, n.text, e.full_name as employee, n.link, n.created_at, n.read_at is not null as read from notification n"
                        + " left join employee e on e.id = n.employee_id and " + (Actor.require().can(Permission.PEOPLE_VIEW) ? "true" + PeopleFilter.scope() : "false")
                        + " where n.user_id = ctx_user() order by n.id desc limit 50").params(PeopleFilter.scopeParams())
                .query(View.class).list();
        return new Inbox(items, db.sql("select count(*) from notification where user_id = ctx_user() and read_at is null").query(Long.class).single());
    }

    /** Marca como lidos os avisos até o informado, para não apagar um que chegou enquanto a pessoa lia. */
    @PostMapping("/read/{last}")
    @PreAuthorize("hasAuthority('MEMBER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read(@PathVariable long last) {
        db.sql("update notification set read_at = now() where user_id = ctx_user() and read_at is null and id <= :last").param("last", last).update();
    }

    /** Avisa cada pessoa uma vez, menos quem fez a ação. Requer a transação da empresa. */
    public void send(Collection<UUID> users, String text, String link) { send(users, false, text, link); }

    /** @param self rotinas automáticas avisam também a pessoa em nome de quem rodam */
    public void send(Collection<UUID> users, boolean self, String text, String link) { send(users, self, text, link, null); }

    /** @param employee de quem se trata; o nome nunca vai no texto, porque nem todos podem vê-lo */
    public void send(Collection<UUID> users, boolean self, String text, String link, UUID employee) {
        UUID me = self ? null : Actor.current().map(Actor::userId).orElse(null);
        var targets = users.stream().filter(Objects::nonNull).filter(u -> !u.equals(me)).distinct().toArray(UUID[]::new);
        if (targets.length == 0) return;
        db.sql("insert into notification (tenant_id, user_id, text, link, employee_id) select ctx_tenant(), u, :text, :link, :employee from unnest(:users) u")
                .param("employee", employee, java.sql.Types.OTHER)
                .param("text", text).param("link", link).param("users", targets).update();
    }

    /** @param key o aviso com a mesma chave não se repete para a mesma pessoa */
    public void sendOnce(UUID user, String key, String text, String link) { sendOnce(user, key, text, link, null); }

    public void sendOnce(UUID user, String key, String text, String link, UUID employee) {
        db.sql("insert into notification (tenant_id, user_id, text, link, dedupe, employee_id) values (ctx_tenant(), :user, :text, :link, :key, :employee) on conflict do nothing")
                .param("employee", employee, java.sql.Types.OTHER)
                .param("user", user).param("text", text).param("link", link).param("key", key).update();
    }

    @Scheduled(fixedDelayString = "PT30M")
    void remindDueTasks() { db.sql("select notify_due_tasks()").query().listOfRows(); }
}
