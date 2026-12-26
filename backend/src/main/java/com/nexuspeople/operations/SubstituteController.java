package com.nexuspeople.operations;

import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Quem decide aprovações no lugar de outra pessoa durante um período. A regra de não aprovar o próprio pedido continua valendo. */
@RestController
@RequestMapping("/api/substitutes")
@Transactional
public class SubstituteController {
    private static final int MAX_DAYS = 180;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    record View(UUID userId, String name, UUID substituteId, String substitute, LocalDate startsOn, LocalDate endsOn, boolean active) {}
    record Input(@NotNull(message = "Escolha quem substitui.") UUID substituteId, @NotNull(message = "Informe o início.") LocalDate startsOn,
                 @NotNull(message = "Informe o fim.") LocalDate endsOn) {}

    private final JdbcClient db;
    private final TaskService tasks;
    private final Notifications notifications;
    private final Audit audit;

    SubstituteController(JdbcClient db, TaskService tasks, Notifications notifications, Audit audit) {
        this.db = db;
        this.tasks = tasks;
        this.notifications = notifications;
        this.audit = audit;
    }

    /** As que envolvem quem pergunta ou, com a permissão de gerenciar tarefas, todas. Períodos encerrados não aparecem. */
    @GetMapping
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @Transactional(readOnly = true)
    public List<View> list() {
        return db.sql("""
                select s.user_id, m.display_name as name, s.substitute_id, b.display_name as substitute, s.starts_on, s.ends_on, brazil_today() >= s.starts_on as active
                from approval_substitute s join membership m on m.user_id = s.user_id join membership b on b.user_id = s.substitute_id
                where s.ends_on >= brazil_today() and (:all or ctx_user() in (s.user_id, s.substitute_id)) order by s.starts_on, lower(m.display_name)""")
                .param("all", Actor.require().can(Permission.TASKS_MANAGE)).query(View.class).list();
    }

    @PutMapping("/{user}")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void save(@PathVariable UUID user, @Valid @RequestBody Input body) {
        assertMine(user);
        if (user.equals(body.substituteId())) throw ApiException.invalid("Escolha outra pessoa para substituir.");
        if (body.endsOn().isBefore(body.startsOn())) throw ApiException.invalid("O fim não pode ser antes do início.");
        if (body.endsOn().isBefore(LocalDate.now(TaskService.BRAZIL))) throw ApiException.invalid("O período já terminou.");
        if (body.startsOn().plusDays(MAX_DAYS).isBefore(body.endsOn())) throw ApiException.invalid("O período pode ter até " + MAX_DAYS + " dias.");
        tasks.assertApprover(user);
        tasks.assertApprover(body.substituteId());
        db.sql("""
                insert into approval_substitute (tenant_id, user_id, substitute_id, starts_on, ends_on, created_by) values (ctx_tenant(), :user, :substitute, :starts, :ends, ctx_user())
                on conflict (tenant_id, user_id) do update set substitute_id = excluded.substitute_id, starts_on = excluded.starts_on, ends_on = excluded.ends_on, created_by = ctx_user(), created_at = now()""")
                .param("user", user).param("substitute", body.substituteId()).param("starts", body.startsOn()).param("ends", body.endsOn()).update();
        String period = body.startsOn().equals(body.endsOn()) ? "em " + DAY.format(body.startsOn()) : "de " + DAY.format(body.startsOn()) + " a " + DAY.format(body.endsOn());
        notifications.send(List.of(body.substituteId()), false, "Você decide as aprovações de " + name(user) + " " + period, "/tarefas?approval=true");
        notifications.send(List.of(user), false, name(body.substituteId()) + " decide as suas aprovações " + period, "/conta");
        audit.record("SUBSTITUTE_SET", "USER", null, Map.of("user", name(user), "substitute", name(body.substituteId()), "from", body.startsOn(), "to", body.endsOn()));
    }

    @DeleteMapping("/{user}")
    @PreAuthorize("hasAuthority('TASKS_USE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID user) {
        assertMine(user);
        UUID substitute = db.sql("delete from approval_substitute where user_id = :user returning substitute_id").param("user", user).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        notifications.send(List.of(substitute, user), false, "Terminou a substituição de " + name(user) + " nas aprovações", "/tarefas");
        audit.record("SUBSTITUTE_REMOVED", "USER", null, Map.of("user", name(user), "substitute", name(substitute)));
    }

    /** Cada pessoa indica o próprio substituto; quem gerencia as tarefas indica o de quem faltou sem avisar. */
    private static void assertMine(UUID user) {
        var me = Actor.require();
        if (!me.userId().equals(user) && !me.can(Permission.TASKS_MANAGE)) throw ApiException.forbidden("Só a própria pessoa ou quem gerencia as tarefas pode indicar um substituto.");
    }

    private String name(UUID user) { return db.sql("select display_name from membership where user_id = :id").param("id", user).query(String.class).single(); }
}
