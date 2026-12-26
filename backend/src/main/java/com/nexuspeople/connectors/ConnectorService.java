package com.nexuspeople.connectors;

import com.nexuspeople.access.ActAs;
import com.nexuspeople.access.Actor;
import com.nexuspeople.access.Permission;
import com.nexuspeople.imports.ImportService;
import com.nexuspeople.operations.Notifications;
import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import com.nexuspeople.shared.TenantScope;
import com.nexuspeople.shared.Vault;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Busca dados na API de uma fonte e os entrega à importação. A rede é usada fora de transação, para não prender o banco. */
@Service
public class ConnectorService {
    private static final Logger LOG = LoggerFactory.getLogger(ConnectorService.class);
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private static final Duration INTERACTIVE = Duration.ofSeconds(45), BACKGROUND = Duration.ofMinutes(10);

    record Input(ConnectorConfig config, String secret, Integer everyHours, int runHour) {}
    record Run(UUID id, boolean automatic, String status, OffsetDateTime startedAt, OffsetDateTime finishedAt, Integer records, String error, UUID importId) {}
    record View(ConnectorConfig config, boolean hasSecret, Integer everyHours, int runHour, OffsetDateTime nextRunAt, String responsible, boolean mapped, List<Run> runs) {}
    record Tested(int records, List<String> columns) {}
    record Synced(UUID importId, boolean review) {}
    private record Connector(UUID id, UUID sourceId, String sourceName, boolean sourceActive, String config, String secret, Integer everyHours, int runHour, int failures, UUID runAs) {}
    private record Due(UUID tenantId, UUID connectorId, UUID userId) {}

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Vault vault;
    private final SafeHttp http;
    private final ApiReader reader;
    private final ImportService imports;
    private final Notifications notifications;
    private final ActAs actAs;
    private final TenantScope scope;
    private final Audit audit;
    private final ObjectMapper json;

    ConnectorService(JdbcClient db, TransactionTemplate tx, Vault vault, SafeHttp http, ApiReader reader, ImportService imports, Notifications notifications,
                     ActAs actAs, TenantScope scope, Audit audit, ObjectMapper json) {
        this.db = db;
        this.tx = tx;
        this.vault = vault;
        this.http = http;
        this.reader = reader;
        this.imports = imports;
        this.notifications = notifications;
        this.actAs = actAs;
        this.scope = scope;
        this.audit = audit;
        this.json = json;
    }

    /** Nulo quando a fonte ainda não tem conexão. */
    View view(UUID sourceId) {
        return tx.execute(t -> find("c.source_id", sourceId).map(c -> new View(config(c), c.secret() != null, c.everyHours(), c.runHour(),
                db.sql("select next_run_at from connector where id = :id").param("id", c.id()).query((rs, i) -> rs.getObject(1, OffsetDateTime.class)).optional().orElse(null),
                db.sql("select display_name from membership where user_id = :u").param("u", c.runAs()).query(String.class).optional().orElse(null),
                imports.hasMapping(sourceId),
                db.sql("""
                        select r.id, r.automatic, case when r.status = 'REVIEW' and i.status = 'DONE' then 'DONE' else r.status end as status,
                               r.started_at, r.finished_at, r.records, r.error, r.import_id
                        from connector_run r left join import_run i on i.id = r.import_id where r.connector_id = :id order by r.started_at desc limit 30""").param("id", c.id()).query(Run.class).list())).orElse(null));
    }

    void save(UUID sourceId, Input input) {
        var c = input.config();
        var uri = http.check(c.url());
        boolean oauth = c.auth() == ConnectorConfig.Auth.OAUTH;
        if (oauth) http.check(c.tokenUrl());
        if (c.auth() == ConnectorConfig.Auth.HEADER && !c.authName().matches("[A-Za-z0-9-]{1,100}")) throw ApiException.invalid("Informe o nome do cabeçalho, como X-Api-Key.");
        if ((oauth || c.auth() == ConnectorConfig.Auth.BASIC) && c.authName().isEmpty()) throw ApiException.invalid("Informe o usuário da API.");
        if (c.paging() == ConnectorConfig.Paging.PAGE && c.pageParam().isEmpty()) throw ApiException.invalid("Informe o parâmetro que leva o número da página.");
        if (c.paging() == ConnectorConfig.Paging.NEXT && c.nextPath().isEmpty()) throw ApiException.invalid("Informe onde a resposta traz a próxima página.");
        if (input.everyHours() != null && !List.of(1, 6, 12, 24, 168).contains(input.everyHours())) throw ApiException.invalid("Frequência inválida.");
        if (input.runHour() < 0 || input.runHour() > 23) throw ApiException.invalid("Horário inválido.");
        String secret = input.secret() == null || input.secret().isBlank() ? null : input.secret().trim();
        if (secret != null && (secret.length() > 4000 || !secret.chars().allMatch(ch -> ch >= 32 && ch != 127))) throw ApiException.invalid("A credencial tem caracteres inválidos.");

        tx.executeWithoutResult(t -> {
            if (!db.sql("select not builtin from data_source where id = :id").param("id", sourceId).query(Boolean.class).optional().orElse(false)) throw ApiException.notFound();
            if (input.everyHours() != null) {
                assertMayRun();
                if (!imports.hasMapping(sourceId)) throw ApiException.conflict("Antes de agendar, faça uma busca, confira as colunas e guarde o mapeamento.");
            }
            var old = find("c.source_id", sourceId).orElse(null);
            String stored = null;
            UUID id = old == null ? UUID.randomUUID() : old.id();
            if (c.auth() != ConnectorConfig.Auth.NONE) {
                if (secret != null) stored = vault.encrypt(secret, context(id));
                else if (old == null || old.secret() == null) throw ApiException.invalid("Informe a credencial da API.");
                else {
                    var before = config(old);
                    // Sem isto, bastaria trocar o endereço para receber a credencial guardada por outra pessoa.
                    if (!ApiReader.sameServer(uri, http.check(before.url())) || !target(c).equals(target(before)))
                        throw ApiException.invalid("O servidor ou a forma de acesso mudou. Informe a credencial de novo.");
                    stored = old.secret();
                }
            }
            db.sql("""
                    insert into connector (id, tenant_id, source_id, config, secret, every_hours, run_hour, next_run_at, run_as)
                    values (:id, ctx_tenant(), :source, cast(:config as jsonb), :secret, :every, :hour, :next, ctx_user())
                    on conflict (tenant_id, source_id) do update set config = excluded.config, secret = excluded.secret, every_hours = excluded.every_hours,
                        run_hour = excluded.run_hour, next_run_at = excluded.next_run_at, run_as = excluded.run_as, failures = 0, updated_at = now()""")
                    .param("id", id).param("source", sourceId).param("config", json.writeValueAsString(c)).param("secret", stored).param("every", input.everyHours())
                    .param("hour", input.runHour()).param("next", next(input.everyHours(), input.runHour(), 0)).update();
            audit.record("CONNECTOR_SAVED", "SOURCE", sourceId, Map.of("source", sourceName(sourceId), "host", uri.getHost(),
                    "schedule", input.everyHours() == null ? "sem agendamento" : "a cada " + input.everyHours() + " h"));
        });
    }

    void remove(UUID sourceId) {
        tx.executeWithoutResult(t -> {
            var c = find("c.source_id", sourceId).orElseThrow(ApiException::notFound);
            db.sql("delete from connector where id = :id").param("id", c.id()).update();
            audit.record("CONNECTOR_REMOVED", "SOURCE", sourceId, Map.of("source", c.sourceName()));
        });
    }

    /** Lê só a primeira página e mostra só os nomes das colunas: nenhum dado de colaborador aparece aqui. */
    Tested test(UUID sourceId) {
        var c = tx.execute(t -> find("c.source_id", sourceId).orElseThrow(ApiException::notFound));
        var records = reader.read(config(c), secret(c), Instant.now().plus(INTERACTIVE), true);
        return new Tested(records.rows().size(), records.columns());
    }

    /** @param review verdadeiro deixa um rascunho para alguém conferir; falso aplica com o mapeamento guardado */
    Synced sync(UUID sourceId, boolean review) {
        var c = tx.execute(t -> find("c.source_id", sourceId).orElseThrow(ApiException::notFound));
        return run(c, false, review, INTERACTIVE);
    }

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    public void runDue() {
        for (var due : db.sql("select tenant_id, connector_id, user_id from claim_due_connectors()").query(Due.class).list()) {
            var started = new java.util.concurrent.atomic.AtomicBoolean();
            try {
                actAs.run(due.tenantId(), due.userId(), () -> {
                    started.set(true);
                    var c = tx.execute(t -> find("c.id", due.connectorId()).orElseThrow(ApiException::notFound));
                    run(c, true, false, BACKGROUND);
                });
            } catch (ApiException e) {
                // O resto já está no histórico da conexão e virou aviso.
                if (!started.get()) suspend(due, e.getMessage());
            } catch (RuntimeException e) {
                LOG.error("Busca automática {} falhou: {}", due.connectorId(), e.getClass().getName());
            }
        }
    }

    /** Uma fonte passou do prazo combinado sem trazer nada: quem cuida das integrações fica sabendo uma vez por atraso. */
    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT2M")
    public void warnStale() {
        record Late(UUID tenantId, UUID sourceId) {}
        for (var late : db.sql("select tenant_id, source_id from sources_gone_stale()").query(Late.class).list()) tx.executeWithoutResult(t -> {
            scope.enter(null, late.tenantId(), false);
            db.sql("update data_source set stale_told_for = last_received_at where id = :id and stale_told_for is distinct from last_received_at returning name").param("id", late.sourceId()).query(String.class).optional()
                    .ifPresent(name -> notifications.send(managers(), true, "A fonte " + name + " passou do prazo sem receber dados.", "/integracoes/saude"));
        });
    }

    /** Quem configurou saiu da empresa: a busca para até alguém com acesso salvar a conexão de novo. */
    private void suspend(Due due, String message) {
        tx.executeWithoutResult(t -> {
            scope.enter(null, due.tenantId(), false);
            var c = find("c.id", due.connectorId()).orElseThrow();
            db.sql("update connector set next_run_at = null where id = :id").param("id", c.id()).update();
            db.sql("insert into connector_run (tenant_id, connector_id, automatic, status, finished_at, error) values (ctx_tenant(), :id, true, 'FAILED', now(), :error)")
                    .param("id", c.id()).param("error", message).update();
            tell(c, "A busca automática de " + c.sourceName() + " parou: quem a configurou não tem mais acesso. Abra a conexão e salve de novo.");
        });
    }

    private Synced run(Connector c, boolean automatic, boolean review, Duration limit) {
        UUID run = start(c, automatic);
        try {
            assertMayRun();
            if (!c.sourceActive()) throw ApiException.conflict("Esta fonte está pausada.");
            var records = reader.read(config(c), secret(c), Instant.now().plus(limit), false);
            if (records.rows().isEmpty()) throw SafeHttp.failed("A API não devolveu nenhum registro.");
            return tx.execute(t -> {
                UUID importId = imports.receive(c.sourceId(), "API " + ZonedDateTime.now(ZONE).format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy HH'h'mm")), records.csv());
                if (!review) imports.runMapped(importId);
                db.sql("update connector_run set status = :status, finished_at = now(), records = :records, import_id = :import where id = :id")
                        .param("status", review ? "REVIEW" : "DONE").param("records", records.rows().size()).param("import", importId).param("id", run).update();
                if (automatic) reschedule(c, 0);
                else db.sql("update connector set failures = 0 where id = :id").param("id", c.id()).update();
                if (automatic && c.failures() > 0) tell(c, "A busca automática de " + c.sourceName() + " voltou a funcionar.");
                return new Synced(importId, review);
            });
        } catch (RuntimeException e) {
            String message = e instanceof ApiException a ? a.getMessage() : "Erro inesperado.";
            tx.executeWithoutResult(t -> {
                db.sql("update connector_run set status = 'FAILED', finished_at = now(), error = :error where id = :id").param("error", message).param("id", run).update();
                if (!automatic) return;
                reschedule(c, c.failures() + 1);
                if (c.failures() == 0) tell(c, "A busca automática de " + c.sourceName() + " falhou: " + message);
            });
            throw e;
        }
    }

    private UUID start(Connector c, boolean automatic) {
        try {
            return tx.execute(t -> {
                // Se o servidor caiu no meio de uma busca, ela não pode impedir as próximas.
                db.sql("""
                        update connector_run set status = 'FAILED', finished_at = now(), error = 'Interrompida.'
                        where connector_id = :id and status = 'RUNNING' and started_at < now() - interval '15 minutes'""").param("id", c.id()).update();
                return db.sql("insert into connector_run (tenant_id, connector_id, automatic) values (ctx_tenant(), :id, :automatic) returning id")
                        .param("id", c.id()).param("automatic", automatic).query(UUID.class).single();
            });
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("Já há uma busca em andamento nesta fonte.");
        }
    }

    /** Fala com o servidor da API em nome da empresa e grava colaboradores: exige os dois acessos, sem restrição de departamento. */
    private static void assertMayRun() {
        var me = Actor.require();
        if (!me.can(Permission.SOURCES_MANAGE) || !me.can(Permission.IMPORTS_RUN) || !me.departmentIds().isEmpty() || !me.unitIds().isEmpty())
            throw ApiException.forbidden("Buscar dados na API exige acesso a fontes e importações da empresa toda.");
    }

    private void tell(Connector c, String text) {
        notifications.send(managers(), true, text, "/integracoes/conexao/" + c.sourceId());
    }

    private List<UUID> managers() {
        return db.sql("select m.user_id from membership m join role r on r.id = m.role_id where m.status = 'ACTIVE' and 'SOURCES_MANAGE' = any(r.permissions)").query(UUID.class).list();
    }

    private void reschedule(Connector c, int failures) {
        db.sql("update connector set failures = :failures, next_run_at = :next where id = :id and every_hours is not null")
                .param("failures", failures).param("next", next(c.everyHours(), c.runHour(), failures)).param("id", c.id()).update();
    }

    /** Depois de uma falha tenta em 15 min, 30 min, 1 h…, sem passar do horário normal. */
    static OffsetDateTime next(Integer everyHours, int runHour, int failures) {
        if (everyHours == null) return null;
        var now = ZonedDateTime.now(ZONE);
        var regular = now.plusHours(everyHours);
        if (everyHours >= 24) {
            regular = now.toLocalDate().atTime(runHour, 0).atZone(ZONE);
            if (!regular.isAfter(now)) regular = regular.plusDays(everyHours / 24);
        }
        var retry = now.plusMinutes(15L << Math.min(Math.max(failures - 1, 0), 10));
        return (failures > 0 && retry.isBefore(regular) ? retry : regular).toOffsetDateTime();
    }

    private java.util.Optional<Connector> find(String column, UUID id) {
        return db.sql("""
                select c.id, c.source_id, s.name as source_name, s.active as source_active, c.config::text as config, c.secret, c.every_hours, c.run_hour, c.failures, c.run_as
                from connector c join data_source s on s.id = c.source_id where\s""" + column + " = :id").param("id", id).query(Connector.class).optional();
    }

    private String sourceName(UUID id) { return db.sql("select name from data_source where id = :id").param("id", id).query(String.class).single(); }
    private ConnectorConfig config(Connector c) { return json.readValue(c.config(), ConnectorConfig.class); }
    private String secret(Connector c) { return c.secret() == null ? null : vault.decrypt(c.secret(), context(c.id())); }
    private static String context(UUID id) { return Actor.require().tenantId() + "|" + id + "|connector"; }
    private static List<Object> target(ConnectorConfig c) { return List.of(c.auth(), c.authName(), c.tokenUrl()); }
}
