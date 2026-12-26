package com.nexuspeople;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** O modelo é um servidor falso: o que se testa é o que sai daqui e o que se faz com a resposta. */
class AssistantTest extends IntegrationTest {
    private HttpServer server;
    private final List<JsonNode> requests = Collections.synchronizedList(new ArrayList<>());
    private final Deque<String> replies = new ArrayDeque<>();
    private volatile int status = 200;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 18089), 0);
        server.createContext("/", x -> {
            requests.add(json.readTree(x.getRequestBody().readAllBytes()));
            byte[] body = (status == 200 ? replies.poll() : "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"segredo do provedor\"}}").getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(status, body.length);
            try (var out = x.getResponseBody()) { out.write(body); }
        });
        server.start();
    }

    @AfterEach
    void stopServer() { server.stop(0); }

    private String message(String stop, Object... content) {
        return json.writeValueAsString(Map.of("id", "msg_1", "type", "message", "role", "assistant", "model", "claude-opus-5-6", "content", List.of(content),
                "stop_reason", stop, "usage", Map.of("input_tokens", 100, "output_tokens", 20)));
    }

    private void says(String text) { replies.add(message("end_turn", Map.of("type", "text", "text", text))); }
    private void uses(String tool, Map<String, ?> input) {
        replies.add(message("tool_use", Map.of("type", "thinking", "thinking", "", "signature", "assinatura-1"), Map.of("type", "tool_use", "id", "toolu_1", "name", tool, "input", input)));
    }

    private Client enabled() {
        var c = newCompany();
        c.call("PUT", "/api/assistant", Map.of("enabled", true)).expect(204);
        return c;
    }

    private static Response ask(Client c, String text) { return c.post("/api/assistant", Map.of("text", text)); }
    private JsonNode toolResult() {
        var messages = requests.getLast().get("messages");
        return messages.get(messages.size() - 1).get("content").get(0);
    }

    private List<String> offered() { return requests.getFirst().get("tools").valueStream().map(t -> t.get("name").asString()).toList(); }

    @Test
    void sohFuncionaDepoisQueAEmpresaLiga() {
        var c = newCompany();
        assertThat(c.get("/api/assistant").get("available").asBoolean()).isTrue();
        ask(c, "Oi").expect(409);
        newUser(c, Map.of("roleId", c.role("RH"))).call("PUT", "/api/assistant", Map.of("enabled", true)).expect(403);
        assertThat(requests).isEmpty();
        c.call("PUT", "/api/assistant", Map.of("enabled", true)).expect(204);
        says("Olá.");
        assertThat(ask(c, "Oi").expect(200).body().get("text").asString()).isEqualTo("Olá.");
        ask(newUser(c, Map.of("roleId", c.role("Consulta"))), "Oi").expect(403);
        ask(newCompany(), "Oi").expect(409);
    }

    @Test
    void contaComORecorteDeQuemPerguntaESemNomes() {
        var c = enabled();
        UUID it = c.structure("DEPARTMENTS", "TI"), hr = c.structure("DEPARTMENTS", "RH"), manual = c.source("Cadastro manual");
        c.person(manual, Map.of("FULL_NAME", "Ana Secreta", "DEPARTMENT", it.toString(), "CPF", "529.982.247-25", "SALARY", "4500"));
        c.person(manual, Map.of("FULL_NAME", "Beto Secreto", "DEPARTMENT", hr.toString()));
        var manager = newUser(c, Map.of("roleId", c.role("Gestor"), "departmentIds", List.of(it)));

        uses("contar_colaboradores", Map.of("status", "ACTIVE"));
        says("São 2.");
        var answer = ask(c, "Quantos somos?").expect(200).body();
        assertThat(toolResult().get("content").toString()).contains("total").contains("2");
        assertThat(answer.get("links").get(0).get("href").asString()).isEqualTo("/pessoas?status=ACTIVE");
        assertThat(answer.get("consulted").get(0).asString()).isEqualTo("Pessoas");

        uses("contar_colaboradores", Map.of("status", "ACTIVE"));
        says("É 1.");
        ask(manager, "Quantos somos?").expect(200);
        assertThat(json.readTree(toolResult().get("content").isArray() ? toolResult().get("content").get(0).get("text").asString() : toolResult().get("content").asString()).get("total").asInt()).isEqualTo(1);
        assertThat(requests.getLast().toString()).contains("restrito");

        uses("consultar_indicadores", Map.of("from", "2026-01", "to", "2026-06"));
        uses("contar_colaboradores", Map.of("groupBy", List.of("DEPARTMENT")));
        uses("consultar_tarefas", Map.of("everyone", true));
        uses("consultar_processos", Map.of());
        uses("consultar_integracoes", Map.of());
        uses("consultar_estrutura", Map.of());
        says("Pronto.");
        c.post("/api/tasks", Map.of("title", "Ligar", "employeeId", c.get("/api/people").get("items").get(0).get("id").asString())).expect(201);
        ask(c, "Me conte tudo").expect(200);
        for (var r : requests.getLast().get("messages")) assertThat(r.toString()).doesNotContain("\"is_error\":true");
        assertThat(requests.toString()).contains("Ligar").doesNotContain("Secret", "52998224725", "529.982", "4500");
    }

    @Test
    void soOfereceOQueAPessoaPodeEConfereDeNovo() {
        var c = enabled();
        c.post("/api/roles", Map.of("name", "Só assistente e tarefas", "description", "", "permissions", List.of("ASSISTANT_USE", "TASKS_USE"))).expect(201);
        var user = newUser(c, Map.of("roleId", c.role("Só assistente e tarefas")));
        uses("consultar_indicadores", Map.of("from", "2026-01", "to", "2026-02"));
        says("Você não tem acesso.");
        ask(user, "Turnover?").expect(200);
        assertThat(offered()).containsExactlyInAnyOrder("consultar_tarefas", "consultar_processos", "propor_tarefa");
        assertThat(toolResult().get("is_error").asBoolean()).isTrue();
    }

    @Test
    void propoeTarefaMasNaoCria() {
        var c = enabled();
        uses("propor_tarefa", Map.of("title", "Revisar cadastros", "dueOn", "2026-12-30", "priority", "HIGH"));
        says("Confira a proposta.");
        var answer = ask(c, "Crie uma tarefa").expect(200).body();
        assertThat(answer.get("proposals").get(0).get("title").asString()).isEqualTo("Revisar cadastros");
        assertThat(c.get("/api/tasks?scope=all").get("items")).isEmpty();
        uses("propor_tarefa", Map.of("title", "x", "campo", "inventado"));
        says("Não deu.");
        assertThat(ask(c, "Outra").expect(200).body().get("proposals")).isEmpty();
    }

    @Test
    void conversaContinuaIntactaESohParaQuemComecou() {
        var c = enabled();
        uses("consultar_processos", Map.of());
        says("Nenhum.");
        var first = ask(c, "Processos?").expect(200).body();
        says("De nada.");
        var next = Map.of("text", "Obrigada", "conversationId", first.get("conversationId").asString());
        c.post("/api/assistant", next).expect(200);
        JsonNode before = requests.get(1).get("messages"), after = requests.get(2).get("messages");
        assertThat(after.size()).isEqualTo(before.size() + 2);
        for (int i = 0; i < before.size(); i++) assertThat(after.get(i)).isEqualTo(before.get(i));
        assertThat(after.toString()).contains("assinatura-1");
        assertThat(requests.get(2).get("system")).isEqualTo(requests.get(0).get("system"));

        int sent = requests.size();
        newUser(c, Map.of("roleId", c.role("Administrador da empresa"))).post("/api/assistant", next).expect(409);
        assertThat(requests).hasSize(sent);
        assertThat(db.sql("select count(*) from assistant_conversation").query(Long.class).single()).as("sem contexto, nada é visível").isZero();
    }

    @Test
    void falhasNaoVazamDetalhesERecusaNaoViraResposta() {
        var c = enabled();
        status = 401;
        assertThat(ask(c, "Oi").expect(503).body().toString()).doesNotContain("segredo", "chave-de-teste");
        status = 200;
        replies.add(message("refusal"));
        ask(c, "Oi").expect(422);
        replies.add(message("max_tokens", Map.of("type", "text", "text", "Resposta pela met")));
        ask(c, "Oi").expect(422);
        for (int i = 0; i < 8; i++) uses("consultar_processos", Map.of());
        ask(c, "Oi").expect(422);
        assertThat(replies).isEmpty();
        assertThat(c.get("/api/audit").toString()).contains("ASSISTANT_ENABLED").doesNotContain("Oi\"");
    }

    @Test
    void respeitaOLimiteDaEmpresa() {
        var c = enabled();
        tx.executeWithoutResult(t -> {
            scope.enter(null, UUID.fromString(c.get("/api/session").get("tenantId").asString()), false);
            db.sql("insert into assistant_use (tenant_id, user_id, model) select ctx_tenant(), user_id, 'x' from membership, generate_series(1, 40)").update();
        });
        ask(c, "Oi").expect(429);
        assertThat(requests).isEmpty();
    }
}
