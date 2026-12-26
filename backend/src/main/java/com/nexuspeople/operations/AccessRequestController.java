package com.nexuspeople.operations;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Pedido de acesso a uma área. Atender não muda nada sozinho: quem administra ajusta o perfil da pessoa e responde. */
@RestController
@RequestMapping("/api/access-requests")
@Transactional
public class AccessRequestController {
    /** @param membershipId para abrir o acesso da pessoa em Usuários; @param has a pessoa já tem a permissão pedida */
    record View(UUID id, UUID membershipId, String name, String roleName, Permission permission, String label, String reason, String status, String answer, OffsetDateTime createdAt, boolean has) {}
    record Option(Permission code, String group, String label) {}
    record Mine(List<View> requests, List<Option> missing) {}
    record Input(@NotNull(message = "Escolha o que você precisa.") Permission permission, @NotBlank(message = "Conte para que você precisa.") @Size(max = 1000) String reason) {}
    record Answer(boolean granted, @Size(max = 1000) String answer) {}

    private final JdbcClient db;
    private final Notifications notifications;
    private final Audit audit;

    AccessRequestController(JdbcClient db, Notifications notifications, Audit audit) {
        this.db = db;
        this.notifications = notifications;
        this.audit = audit;
    }

    private List<View> requests(String where) {
        return db.sql("select a.*, m.id as membership_id, m.display_name, r.name as role_name, a.permission = any(r.permissions) as has from access_request a"
                + " join membership m on m.user_id = a.user_id join role r on r.id = m.role_id where " + where).query((rs, i) -> {
            var permission = Permission.valueOf(rs.getString("permission"));
            return new View(rs.getObject("id", UUID.class), rs.getObject("membership_id", UUID.class), rs.getString("display_name"), rs.getString("role_name"), permission, permission.label,
                    rs.getString("reason"), rs.getString("status"), rs.getString("answer"), rs.getObject("created_at", OffsetDateTime.class), rs.getBoolean("has"));
        }).list();
    }

    @GetMapping("/mine")
    @PreAuthorize("hasAuthority('MEMBER')")
    @Transactional(readOnly = true)
    public Mine mine() {
        return new Mine(requests("a.user_id = ctx_user() order by a.created_at desc limit 10"),
                Arrays.stream(Permission.values()).filter(p -> !Actor.require().can(p)).map(p -> new Option(p, p.group, p.label)).toList());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('MEMBER')")
    @ResponseStatus(HttpStatus.CREATED)
    public void ask(@Valid @RequestBody Input body) {
        if (Actor.require().can(body.permission())) throw ApiException.conflict("Você já tem este acesso. Atualize a página.");
        if (db.sql("insert into access_request (tenant_id, user_id, permission, reason) values (ctx_tenant(), ctx_user(), :permission, :reason) on conflict do nothing")
                .param("permission", body.permission().name()).param("reason", body.reason().strip()).update() == 0) throw ApiException.conflict("Você já pediu este acesso. Aguarde a resposta.");
        notifications.send(db.sql("select m.user_id from membership m join role r on r.id = m.role_id where m.status = 'ACTIVE' and 'USERS_MANAGE' = any(r.permissions)").query(UUID.class).list(),
                false, Actor.require().name() + " pediu acesso: " + body.permission().label, "/administracao/usuarios");
        audit.record("ACCESS_REQUESTED", "USER", null, Map.of("permission", body.permission().label));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('USERS_MANAGE')")
    @Transactional(readOnly = true)
    public List<View> open() { return requests("a.status = 'OPEN' order by a.created_at"); }

    @PostMapping("/{id}")
    @PreAuthorize("hasAuthority('USERS_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void answer(@PathVariable UUID id, @Valid @RequestBody Answer body) {
        record Row(UUID userId, String permission, String name, boolean has) {}
        var row = db.sql("select a.user_id, a.permission, m.display_name as name, a.permission = any(r.permissions) as has from access_request a join membership m on m.user_id = a.user_id join role r on r.id = m.role_id"
                + " where a.id = :id and a.status = 'OPEN' for update of a").param("id", id).query(Row.class).optional().orElseThrow(ApiException::notFound);
        if (row.userId().equals(Actor.require().userId())) throw ApiException.forbidden("Outra pessoa precisa responder ao seu pedido.");
        if (body.granted() && !row.has()) throw ApiException.conflict("Primeiro ajuste o perfil da pessoa: o perfil atual não inclui o que ela pediu.");
        String answer = body.answer() == null ? "" : body.answer().strip(), label = Permission.valueOf(row.permission()).label;
        if (!body.granted() && answer.isEmpty()) throw ApiException.invalid("Explique por que está recusando.");
        db.sql("update access_request set status = :status, answer = :answer, answered_by = ctx_user(), answered_at = now() where id = :id")
                .param("status", body.granted() ? "GRANTED" : "REFUSED").param("answer", answer).param("id", id).update();
        notifications.send(List.of(row.userId()), false, (body.granted() ? "Acesso liberado: " : "Pedido de acesso recusado: ") + label, "/conta");
        audit.record("ACCESS_ANSWERED", "USER", null, Map.of("user", row.name(), "permission", label, "granted", body.granted()));
    }
}
