package com.nexuspeople.operations;

import com.nexuspeople.access.Actor;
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
    record View(long id, String text, String link, OffsetDateTime createdAt, boolean read) {}
    record Inbox(List<View> items, long unread) {}

    private final JdbcClient db;

    Notifications(JdbcClient db) { this.db = db; }

    @GetMapping
    @PreAuthorize("hasAuthority('MEMBER')")
    @Transactional(readOnly = true)
    public Inbox inbox() {
        var items = db.sql("select id, text, link, created_at, read_at is not null as read from notification where user_id = ctx_user() order by id desc limit 50")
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
    public void send(Collection<UUID> users, boolean self, String text, String link) {
        UUID me = self ? null : Actor.current().map(Actor::userId).orElse(null);
        var targets = users.stream().filter(Objects::nonNull).filter(u -> !u.equals(me)).distinct().toArray(UUID[]::new);
        if (targets.length == 0) return;
        db.sql("insert into notification (tenant_id, user_id, text, link) select ctx_tenant(), u, :text, :link from unnest(:users) u")
                .param("text", text).param("link", link).param("users", targets).update();
    }

    /** @param key o aviso com a mesma chave não se repete para a mesma pessoa */
    public void sendOnce(UUID user, String key, String text, String link) {
        db.sql("insert into notification (tenant_id, user_id, text, link, dedupe) values (ctx_tenant(), :user, :text, :link, :key) on conflict do nothing")
                .param("user", user).param("text", text).param("link", link).param("key", key).update();
    }

    @Scheduled(fixedDelayString = "PT30M")
    void remindDueTasks() { db.sql("select notify_due_tasks()").query().listOfRows(); }
}
