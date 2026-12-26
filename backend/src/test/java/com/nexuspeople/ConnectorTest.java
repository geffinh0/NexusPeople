package com.nexuspeople;

import com.nexuspeople.connectors.ConnectorService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class ConnectorTest extends IntegrationTest {
    private static final String ANA = "{\"matricula\":\"1\",\"nome\":\"Ana Luz\",\"admissao\":\"2024-02-01T00:00:00Z\",\"salario\":4500.5,\"setor\":{\"nome\":\"TI\"}}";
    private static final String BIA = "{\"matricula\":\"2\",\"nome\":\"Bia Reis\",\"admissao\":\"2023-05-10\",\"salario\":1234.5,\"setor\":{\"nome\":\"TI\"},\"tags\":[{\"a\":1}]}";

    @Autowired ConnectorService connectors;
    @Autowired com.nexuspeople.automation.AutomationService automations;
    private HttpServer server;
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private volatile Function<HttpExchange, String> api = x -> "[" + ANA + "," + BIA + "]";
    private volatile int status = 200;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", x -> {
            requests.add(x.getRequestURI() + " " + x.getRequestHeaders().getFirst("Authorization") + " " + x.getRequestHeaders().getFirst("X-Api-Key"));
            byte[] body = api.apply(x).getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, body.length);
            try (var out = x.getResponseBody()) { out.write(body); }
        });
        server.start();
    }

    @AfterEach
    void stopServer() { server.stop(0); }

    private String url(String path) { return "http://localhost:" + server.getAddress().getPort() + path; }

    private static Map<String, Object> config(String url, Map<String, ?> more) {
        var c = new HashMap<String, Object>(Map.of("url", url, "auth", "NONE", "paging", "NONE", "firstPage", 1));
        c.putAll(more);
        return c;
    }

    private static Map<String, Object> body(Map<String, Object> config, String secret, Integer every) {
        var b = new HashMap<String, Object>(Map.of("config", config, "runHour", 5));
        b.put("secret", secret);
        b.put("everyHours", every);
        return b;
    }

    private Response save(Client c, UUID source, Map<String, Object> config, String secret, Integer every) {
        return c.call("PUT", "/api/sources/" + source + "/connector", body(config, secret, every));
    }

    private JsonNode view(Client c, UUID source) { return c.get("/api/sources/" + source + "/connector").get("connector"); }

    /** Primeira busca, conferida por uma pessoa, que guarda o mapeamento. */
    private void map(Client c, UUID source) {
        c.structure("DEPARTMENTS", "TI");
        var id = UUID.fromString(c.post("/api/sources/" + source + "/connector/sync?review=true", null).expect(200).body().get("importId").asString());
        var request = new HashMap<String, Object>();
        request.put("page", 0);
        var preview = c.post("/api/imports/" + id + "/preview", request).expect(200).body();
        assertThat(preview.get("problem").isNull()).as(preview.toString()).isTrue();
        c.post("/api/imports/" + id + "/run", Map.of("options", preview.get("options"), "saveTemplate", true)).expect(204);
    }

    private void makeDue(UUID source) {
        tx.executeWithoutResult(t -> {
            scope.enter(null, tenantOf(source), false);
            assertThat(db.sql("update connector set next_run_at = now() - interval '1 minute' where source_id = :s").param("s", source).update()).isEqualTo(1);
        });
    }

    private final Map<UUID, UUID> tenants = new HashMap<>();
    private UUID tenantOf(UUID source) { return tenants.get(source); }
    private UUID apiSource(Client c) {
        UUID s = c.newSource("API da folha");
        tenants.put(s, UUID.fromString(c.get("/api/session").get("tenantId").asString()));
        return s;
    }

    @Test
    void buscaPassaPelaConferenciaEDepoisRodaSozinha() {
        var c = newCompany();
        var source = apiSource(c);
        save(c, source, config(url("/func"), Map.of("auth", "HEADER", "authName", "X-Api-Key")), "segredo-123", 6).expect(409); // sem mapeamento não agenda
        save(c, source, config(url("/func"), Map.of("auth", "HEADER", "authName", "X-Api-Key")), "segredo-123", null).expect(204);
        assertThat(view(c, source).toString()).doesNotContain("segredo-123").contains("\"hasSecret\":true");
        var tested = c.post("/api/sources/" + source + "/connector/test", null).expect(200).body();
        assertThat(tested.get("records").asInt()).isEqualTo(2);
        assertThat(tested.toString()).contains("setor.nome").doesNotContain("Ana Luz", "tags");
        assertThat(requests.getLast()).endsWith("segredo-123");
        map(c, source);

        var people = c.get("/api/people").get("items");
        assertThat(people).hasSize(2);
        var bia = c.post("/api/people/" + id(people.get(1)) + "/sensitive", null).body().toString();
        assertThat(bia).contains("1234.5");

        api = x -> "[" + ANA.replace("Ana Luz", "Ana Luz Melo").replace("}}", "},\"nova\":1}") + "," + BIA + "]"; // coluna nova não atrapalha
        save(c, source, config(url("/func"), Map.of("auth", "HEADER", "authName", "X-Api-Key")), null, 24).expect(204);
        makeDue(source);
        connectors.runDue();
        assertThat(c.get("/api/people").get("items").get(0).get("fullName").asString()).isEqualTo("Ana Luz Melo");
        var run = view(c, source).get("runs").get(0);
        assertThat(run.get("status").asString()).isEqualTo("DONE");
        assertThat(run.get("automatic").asBoolean()).isTrue();
        assertThat(c.get("/api/people/" + id(people.get(0))).toString()).contains("\"API\"");
        connectors.runDue(); // já reagendada: nada a fazer
        assertThat(view(c, source).get("runs")).hasSize(2);
    }

    @Test
    void saudeDasIntegracoesMostraFalhaAtrasoEFalhaRepetidaNaoRepeteATarefa() {
        var c = newCompany();
        var source = apiSource(c);
        save(c, source, config(url("/f"), Map.of()), null, null).expect(204);
        map(c, source);
        save(c, source, config(url("/f"), Map.of()), null, 6).expect(204);
        assertThat(c.get("/api/integrations/health").get(0).get("state").asString()).isEqualTo("OK");
        c.post("/api/automations", Map.of("name", "Falha", "active", true, "trigger", "CONNECTOR_FAILED", "config", Map.of(),
                "actions", List.of(Map.of("type", "CREATE_TASK", "text", "Ver a integração", "days", 1)))).expect(201);
        status = 403;
        for (int i = 0; i < 3; i++) { makeDue(source); connectors.runDue(); automations.run(); }
        var tasks = c.get("/api/tasks?scope=all").get("items");
        assertThat(tasks).hasSize(1);
        var health = c.get("/api/integrations/health").get(0);
        assertThat(health.get("state").asString()).isEqualTo("FAILING");
        assertThat(health.get("error").asString()).contains("recusou a credencial");
        assertThat(newUser(c, Map.of("roleId", c.role("Analista"))).get("/api/integrations/health").get(0).get("error").isNull()).isTrue();
        c.post("/api/tasks/" + tasks.get(0).get("id").asString() + "/status", Map.of("status", "DONE")).expect(204);
        makeDue(source); connectors.runDue(); automations.run();
        assertThat(c.get("/api/tasks?scope=all").get("items")).as("falhou de novo depois de resolvida").hasSize(1);

        tx.executeWithoutResult(t -> {
            scope.enter(null, tenantOf(source), false);
            db.sql("update data_source set freshness_days = 2, last_received_at = now() - interval '5 days' where id = :s").param("s", source).update();
        });
        connectors.warnStale();
        connectors.warnStale();
        assertThat(c.get("/api/notifications").toString().split("passou do prazo", -1)).as("avisa uma vez").hasSize(2);
    }

    @Test
    void falhaAutomaticaAvisaUmaVezEARecuperacaoTambem() {
        var c = newCompany();
        var source = apiSource(c);
        save(c, source, config(url("/f"), Map.of()), null, null).expect(204);
        map(c, source);
        save(c, source, config(url("/f"), Map.of()), null, 6).expect(204);
        status = 403;
        for (int i = 0; i < 2; i++) { makeDue(source); connectors.runDue(); }
        assertThat(view(c, source).get("runs").get(0).get("error").asString()).contains("recusou a credencial");
        assertThat(c.get("/api/notifications").get("items")).hasSize(1);
        status = 200;
        makeDue(source);
        connectors.runDue();
        assertThat(c.get("/api/notifications").get("items").get(0).get("text").asString()).contains("voltou a funcionar");
        api = x -> "[]"; // resposta vazia não é "todo mundo saiu"
        c.post("/api/sources/" + source + "/connector/sync?review=false", null).expect(502);
        assertThat(c.get("/api/people").get("total").asInt()).isEqualTo(2);
    }

    @Test
    void paraQuandoQuemConfigurouPerdeOAcesso() {
        var c = newCompany();
        var other = newUser(c, Map.of("roleId", c.role("Administrador da empresa"), "name", "Outra admin"));
        var source = apiSource(c);
        save(other, source, config(url("/f"), Map.of()), null, null).expect(204);
        map(other, source);
        save(other, source, config(url("/f"), Map.of()), null, 6).expect(204);
        tx.executeWithoutResult(t -> {
            scope.enter(null, tenantOf(source), false);
            db.sql("update membership set status = 'DISABLED' where display_name = 'Outra admin'").update();
        });
        makeDue(source);
        int before = requests.size();
        connectors.runDue();
        assertThat(requests).hasSize(before);
        assertThat(view(c, source).get("nextRunAt").isNull()).isTrue();
        assertThat(c.get("/api/notifications").get("items").get(0).get("text").asString()).contains("não tem mais acesso");
    }

    @Test
    void leTodasAsPaginas() {
        var c = newCompany();
        var source = apiSource(c);
        api = x -> switch (x.getRequestURI().getQuery()) {
            case "ativo=sim&page=1" -> "{\"data\":{\"itens\":[" + ANA + "]}}";
            case "ativo=sim&page=2" -> "{\"data\":{\"itens\":[" + BIA + "]}}";
            default -> "{\"data\":{\"itens\":[]}}";
        };
        save(c, source, config(url("/f?ativo=sim"), Map.of("paging", "PAGE", "pageParam", "page", "listPath", "data.itens")), null, null).expect(204);
        c.post("/api/sources/" + source + "/connector/sync?review=true", null).expect(200);
        assertThat(view(c, source).get("runs").get(0).get("records").asInt()).isEqualTo(2);

        api = x -> x.getRequestURI().getPath().equals("/f") ? "{\"itens\":[" + ANA + "],\"next\":\"/g\"}" : "{\"itens\":[" + BIA + "],\"next\":null}";
        save(c, source, config(url("/f"), Map.of("paging", "NEXT", "nextPath", "next")), null, null).expect(204);
        c.post("/api/sources/" + source + "/connector/sync?review=true", null).expect(200);
        assertThat(view(c, source).get("runs").get(0).get("records").asInt()).isEqualTo(2);

        api = x -> "{\"itens\":[" + ANA + "],\"next\":\"https://outro.example.com/g\"}";
        c.post("/api/sources/" + source + "/connector/sync?review=true", null).expect(502);
    }

    @Test
    void oauthTrocaCredencialPorToken() {
        var c = newCompany();
        var source = apiSource(c);
        api = x -> x.getRequestURI().getPath().equals("/token") ? "{\"access_token\":\"tok\"}" : "[" + ANA + "]";
        save(c, source, config(url("/f"), Map.of("auth", "OAUTH", "authName", "cliente", "tokenUrl", url("/token"))), "s3", null).expect(204);
        c.post("/api/sources/" + source + "/connector/test", null).expect(200);
        assertThat(requests.getLast()).startsWith("/f Bearer tok");
    }

    @Test
    void naoAlcancaARedeInternaNemEntregaACredencialAOutroServidor() {
        var c = newCompany();
        var source = apiSource(c);
        save(c, source, config("http://example.com/f", Map.of()), null, null).expect(422);
        save(c, source, config("https://user:x@example.com/f", Map.of()), null, null).expect(422);
        for (String host : List.of("127.0.0.1", "169.254.169.254", "10.0.0.5", "[::1]", "[::ffff:127.0.0.1]", "100.64.0.1", "2130706433")) {
            save(c, source, config("https://" + host + "/f", Map.of()), null, null).expect(204);
            var reply = c.post("/api/sources/" + source + "/connector/test", null);
            assertThat(reply.status()).as(host).isEqualTo(422);
        }
        save(c, source, config(url("/f"), Map.of("auth", "BEARER")), "segredo", null).expect(204);
        save(c, source, config(url("/outra"), Map.of("auth", "BEARER")), null, null).expect(204);
        save(c, source, config("https://example.com/f", Map.of("auth", "BEARER")), null, null).expect(422);
        status = 302;
        c.post("/api/sources/" + source + "/connector/test", null).expect(502);
        assertThat(c.get("/api/audit").toString()).doesNotContain("segredo");
    }

    @Test
    void isolamentoEPermissao() {
        var c = newCompany();
        var source = apiSource(c);
        save(c, source, config(url("/f"), Map.of()), null, null).expect(204);
        var other = newCompany();
        assertThat(view(other, source).isNull()).isTrue();
        save(other, source, config(url("/f"), Map.of()), null, null).expect(404);
        other.post("/api/sources/" + source + "/connector/test", null).expect(404);
        newUser(c, Map.of("roleId", c.role("Analista"))).call("GET", "/api/sources/" + source + "/connector", null).expect(403);
        c.call("DELETE", "/api/sources/" + source + "/connector", null).expect(204);
        assertThat(view(c, source).isNull()).isTrue();
    }
}
