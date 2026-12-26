package com.nexuspeople.automation;

import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/automations")
@Transactional
public class AutomationController {
    record View(UUID id, String name, boolean active, Rule.Trigger trigger, Rule.Config config, List<Rule.Action> actions, String responsible,
                OffsetDateTime lastRunAt, String lastStatus, long runs) {}
    record Run(UUID id, String status, String message, OffsetDateTime createdAt, UUID subjectId) {}
    /** @param past quantas pessoas já passaram desta data há pouco e, por isso, não serão tratadas */
    record Saved(UUID id, long past) {}

    private final JdbcClient db;
    private final Audit audit;
    private final ObjectMapper json;

    AutomationController(JdbcClient db, Audit audit, ObjectMapper json) {
        this.db = db;
        this.audit = audit;
        this.json = json;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('AUTOMATIONS_MANAGE')")
    @Transactional(readOnly = true)
    public List<View> list() {
        return db.sql("""
                select a.*, m.display_name, l.created_at as last_at, l.status as last_status, (select count(*) from automation_run r where r.automation_id = a.id) as runs
                from automation a left join membership m on m.user_id = a.run_as
                left join lateral (select created_at, status from automation_run r where r.automation_id = a.id order by created_at desc limit 1) l on true
                order by a.active desc, lower(a.name)""")
                .query((rs, i) -> new View(rs.getObject("id", UUID.class), rs.getString("name"), rs.getBoolean("active"), Rule.Trigger.valueOf(rs.getString("trigger")),
                        json.readValue(rs.getString("config"), Rule.Config.class), json.readValue(rs.getString("actions"), new TypeReference<>() {}),
                        rs.getString("display_name"), rs.getObject("last_at", OffsetDateTime.class), rs.getString("last_status"), rs.getLong("runs"))).list();
    }

    @GetMapping("/{id}/runs")
    @PreAuthorize("hasAuthority('AUTOMATIONS_MANAGE')")
    @Transactional(readOnly = true)
    public List<Run> runs(@PathVariable UUID id) {
        return db.sql("select id, status, message, created_at, subject_id from automation_run where automation_id = :id order by created_at desc limit 100").param("id", id).query(Run.class).list();
    }

    @PostMapping
    @PreAuthorize("hasAuthority('AUTOMATIONS_MANAGE')")
    @ResponseStatus(HttpStatus.CREATED)
    public Saved create(@Valid @RequestBody Rule rule) {
        return saved(save("insert into automation (tenant_id, name, active, trigger, config, actions, run_as) values (ctx_tenant(), :name, :active, :trigger, "
                + "cast(:config as jsonb), cast(:actions as jsonb), ctx_user()) returning id", null, rule), rule);
    }

    /** Quem salva passa a ser a pessoa em nome de quem a automação age. */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('AUTOMATIONS_MANAGE')")
    public Saved update(@PathVariable UUID id, @Valid @RequestBody Rule rule) {
        return saved(save("update automation set name = :name, active = :active, trigger = :trigger, config = cast(:config as jsonb), actions = cast(:actions as jsonb), "
                + "run_as = ctx_user(), updated_at = now() where id = :id returning id", id, rule), rule);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('AUTOMATIONS_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        AutomationService.assertMayManage();
        String name = db.sql("delete from automation where id = :id returning name").param("id", id).query(String.class).optional().orElseThrow(ApiException::notFound);
        audit.record("AUTOMATION_DELETED", "AUTOMATION", id, Map.of("name", name));
    }

    /** Uma automação só olha para a frente. Quem a cria precisa saber que os casos recentes ficaram para trás. */
    private Saved saved(UUID id, Rule rule) {
        if (rule.trigger() != Rule.Trigger.EMPLOYEE_DATE || !rule.active()) return new Saved(id, 0);
        return new Saved(id, db.sql("select count(*) from employee e where employee_date(e.id, :field) + :days between brazil_today() - 60 and brazil_today() - 1")
                .param("field", rule.config().field()).param("days", rule.config().days()).query(Long.class).single());
    }

    /** Tenta de novo o que falhou, depois de resolvida a causa. */
    @PostMapping("/runs/{run}/retry")
    @PreAuthorize("hasAuthority('AUTOMATIONS_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void retry(@PathVariable UUID run) {
        AutomationService.assertMayManage();
        if (db.sql("update automation_run set status = 'PENDING', message = null, finished_at = null where id = :id and status = 'FAILED'").param("id", run).update() == 0)
            throw ApiException.conflict("Só é possível repetir uma execução que falhou.");
    }

    private UUID save(String sql, UUID id, Rule rule) {
        AutomationService.assertMayManage();
        check(rule);
        UUID saved = db.sql(sql).param("id", id, java.sql.Types.OTHER).param("name", rule.name().trim()).param("active", rule.active()).param("trigger", rule.trigger().name())
                .param("config", json.writeValueAsString(rule.config())).param("actions", json.writeValueAsString(rule.actions()))
                .query(UUID.class).optional().orElseThrow(ApiException::notFound);
        audit.record("AUTOMATION_SAVED", "AUTOMATION", saved, Map.of("name", rule.name().trim(), "active", rule.active()));
        return saved;
    }

    /** O que está errado aparece ao salvar, não quando a automação rodar sozinha. */
    private void check(Rule rule) {
        String field = rule.config().field();
        var allowed = switch (rule.trigger()) {
            case EMPLOYEE_CHANGED -> Set.of("STATUS", "DEPARTMENT", "UNIT", "POSITION");
            case EMPLOYEE_DATE -> Set.of("HIRED_ON", "TERMINATED_ON", "TRIAL_FIRST_ENDS_ON", "TRIAL_ENDS_ON", "VACATION_LIMIT", "VACATION_STARTS_ON", "MEDICAL_EXAM_DUE", "LEAVE_ENDS_ON");
            default -> null;
        };
        if (allowed != null && (field == null || !allowed.contains(field))) throw ApiException.invalid("Complete o gatilho.");
        if (rule.trigger() == Rule.Trigger.MONTHLY && (rule.config().days() < 1 || rule.config().days() > 20)) throw ApiException.invalid("Escolha do 1º ao 20º dia útil do mês.");
        if (rule.config().category() != null && !db.sql("select exists (select 1 from document_category where id = :id)").param("id", rule.config().category()).query(Boolean.class).single())
            throw ApiException.invalid("Escolha uma categoria de documento que exista.");
        for (var a : rule.actions()) {
            if (a.type() != Rule.Type.START_PROCESS && (a.text() == null || a.text().isBlank())) throw ApiException.invalid("Escreva o texto de cada tarefa e aviso.");
            if (a.type() == Rule.Type.NOTIFY && a.users().isEmpty()) throw ApiException.invalid("Escolha quem recebe o aviso.");
            for (UUID user : a.users()) assertMember(user);
            if (a.type() != Rule.Type.NOTIFY && a.assigneeId() != null) assertMember(a.assigneeId());
            if (a.type() != Rule.Type.START_PROCESS) continue;
            Boolean asks = db.sql("select jsonb_path_exists(fields, '$[*] ? (@.required == true)') from process_template where id = :id and active")
                    .param("id", a.templateId(), java.sql.Types.OTHER).query(Boolean.class).optional().orElseThrow(() -> ApiException.invalid("Escolha um modelo de processo ativo."));
            if (asks) throw ApiException.invalid("Este modelo pede campos obrigatórios ao iniciar, então não pode ser usado em uma automação.");
        }
    }

    private void assertMember(UUID user) {
        if (!db.sql("select exists (select 1 from membership where user_id = :u and status = 'ACTIVE')").param("u", user).query(Boolean.class).single())
            throw ApiException.invalid("Escolha pessoas com acesso ativo à empresa.");
    }
}
