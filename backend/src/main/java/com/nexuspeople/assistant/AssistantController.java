package com.nexuspeople.assistant;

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

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/assistant")
public class AssistantController {
    /** @param available o servidor tem chave configurada */
    record State(boolean available, boolean enabled) {}
    record Question(UUID conversationId, @NotBlank(message = "Escreva a pergunta.") @Size(max = 2000, message = "Resuma a pergunta em até 2000 caracteres.") String text) {}
    record Setting(@NotNull Boolean enabled) {}

    private final JdbcClient db;
    private final AssistantService assistant;
    private final Audit audit;

    AssistantController(JdbcClient db, AssistantService assistant, Audit audit) {
        this.db = db;
        this.assistant = assistant;
        this.audit = audit;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('ASSISTANT_USE', 'COMPANY_MANAGE')")
    @Transactional(readOnly = true)
    public State state() {
        return new State(assistant.configured(), db.sql("select assistant_enabled from tenant where id = ctx_tenant()").query(Boolean.class).single());
    }

    @PutMapping
    @PreAuthorize("hasAuthority('COMPANY_MANAGE')")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void set(@Valid @RequestBody Setting body) {
        db.sql("update tenant set assistant_enabled = :enabled where id = ctx_tenant()").param("enabled", body.enabled()).update();
        audit.record(body.enabled() ? "ASSISTANT_ENABLED" : "ASSISTANT_DISABLED", "COMPANY", null, Map.of());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('ASSISTANT_USE')")
    public AssistantService.Answer ask(@Valid @RequestBody Question body) { return assistant.ask(body.conversationId(), body.text().trim()); }
}
