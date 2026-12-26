package com.nexuspeople;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OperationsTest extends IntegrationTest {
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Sao_Paulo"));

    private static UUID me(Client c) {
        String name = c.get("/api/session").get("user").get("name").asString();
        for (var p : c.get("/api/tasks/people")) if (p.get("name").asString().equals(name)) return id(p);
        throw new AssertionError(name);
    }

    private static UUID task(Client c, String title, UUID assignee, Map<String, ?> more) {
        var body = new HashMap<String, Object>(more);
        body.put("title", title);
        body.put("assigneeId", assignee);
        return id(c.post("/api/tasks", body).expect(201).body());
    }

    private static JsonNode detail(Client c, UUID id) { return c.get("/api/tasks/" + id); }
    private static String notices(Client c) { return c.get("/api/notifications").get("items").toString(); }
    private static UUID template(Client c, String name) {
        for (var t : c.get("/api/process-templates")) if (t.get("name").asString().equals(name)) return id(t);
        throw new AssertionError(name);
    }

    private Client member(Client c, String role) { return newUser(c, Map.of("roleId", c.role(role), "name", role + " " + UUID.randomUUID())); }

    @Test
    void tarefaTemDonoParticipantesComentariosEAvisos() {
        var c = newCompany();
        var analyst = member(c, "Analista");
        var outsider = member(c, "Analista");
        var id = task(c, "Conferir ponto", me(analyst), Map.of("dueOn", TODAY.minusDays(1).toString(), "priority", "HIGH", "items", List.of(Map.of("text", "Filial", "done", false))));

        assertThat(notices(analyst)).contains("Nova tarefa para você: Conferir ponto");
        assertThat(analyst.get("/api/tasks").get("items").get(0).get("overdue").asBoolean()).isTrue();
        assertThat(analyst.get("/api/tasks/summary").get("overdue").asInt()).isEqualTo(1);
        assertThat(outsider.get("/api/tasks?scope=all").get("total").asInt()).isZero();
        outsider.call("GET", "/api/tasks/" + id, null).expect(404);
        outsider.post("/api/tasks/" + id + "/comments", Map.of("body", "oi")).expect(404);

        analyst.post("/api/tasks/" + id + "/comments", Map.of("body", "Falta a filial.")).expect(204);
        assertThat(notices(c)).contains("comentou em Conferir ponto");
        assertThat(notices(analyst)).doesNotContain("comentou");
        analyst.call("PUT", "/api/tasks/" + id, Map.of("title", "Outro")).expect(403);
        analyst.call("PUT", "/api/tasks/" + id + "/items", List.of(Map.of("text", "Filial", "done", true))).expect(204);
        analyst.post("/api/tasks/" + id + "/status", Map.of("status", "DONE")).expect(204);
        var d = detail(c, id);
        assertThat(d.get("task").get("itemsDone").asInt()).isEqualTo(1);
        assertThat(d.get("events").toString()).contains("CREATED", "Falta a filial.", "Concluída");
        c.call("PUT", "/api/tasks/" + id, Map.of("title", "Encerrada")).expect(409);

        // Quem é incluído como participante passa a ver, mas não conclui.
        c.post("/api/tasks/" + id + "/status", Map.of("status", "DOING")).expect(204);
        c.call("PUT", "/api/tasks/" + id, Map.of("title", "Conferir ponto", "assigneeId", me(analyst), "participants", List.of(me(outsider)))).expect(204);
        assertThat(detail(outsider, id).get("canWork").asBoolean()).isFalse();
        outsider.post("/api/tasks/" + id + "/status", Map.of("status", "DONE")).expect(403);

        long last = analyst.get("/api/notifications").get("items").get(0).get("id").asLong();
        analyst.post("/api/notifications/read/" + last, null).expect(204);
        assertThat(analyst.get("/api/notifications").get("unread").asInt()).isZero();
        assertThat(c.get("/api/notifications").get("unread").asInt()).isPositive();
    }

    @Test
    void tarefaRecorrenteGeraAProximaSemAtraso() {
        var c = newCompany();
        var start = TODAY.minusMonths(2).withDayOfMonth(1).plusMonths(1).minusDays(1); // fim de mês
        var id = task(c, "Fechar mês", me(c), Map.of("dueOn", start.toString(), "recurrence", "MONTHLY", "items", List.of(Map.of("text", "x", "done", true))));
        c.post("/api/tasks/" + id + "/status", Map.of("status", "DONE")).expect(204);
        var open = c.get("/api/tasks").get("items");
        assertThat(open).hasSize(1);
        assertThat(LocalDate.parse(open.get(0).get("dueOn").asString())).isAfterOrEqualTo(TODAY);
        assertThat(open.get(0).get("itemsDone").asInt()).isZero();
        c.post("/api/tasks/" + id + "/status", Map.of("status", "DOING")).expect(204);
        c.post("/api/tasks/" + id + "/status", Map.of("status", "DONE")).expect(204);
        assertThat(c.get("/api/tasks").get("total").asInt()).as("reabrir não duplica").isEqualTo(1);
        c.post("/api/tasks", Map.of("title", "Sem prazo", "recurrence", "WEEKLY")).expect(422);
    }

    @Test
    void processoRespeitaAprovacaoEConcluiSozinho() {
        var c = newCompany();
        var approver = member(c, "Gestor");
        var person = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Lia Dias"));
        c.post("/api/process-templates", Map.of("name", "Curto", "active", true, "fields", List.of(Map.of("label", "Motivo", "required", true)), "steps", List.of(
                Map.of("title", "Pedir", "days", 0, "approval", false), Map.of("title", "Aprovar", "days", 1, "approval", true, "assigneeId", me(approver)),
                Map.of("title", "Encerrar", "days", 2, "approval", false)))).expect(201);
        var start = new HashMap<String, Object>(Map.of("templateId", template(c, "Curto"), "employeeId", person));
        c.post("/api/processes", start).expect(422); // campo obrigatório
        start.put("fields", Map.of("Motivo", "Mudança"));
        var id = id(c.post("/api/processes", start).expect(201).body());
        var steps = c.get("/api/processes/" + id).get("steps");
        UUID ask = id(steps.get(0)), approve = id(steps.get(1)), close = id(steps.get(2));

        assertThat(steps.get(2).get("blocked").asBoolean()).isTrue();
        c.post("/api/tasks/" + close + "/status", Map.of("status", "DONE")).expect(409);
        c.post("/api/tasks/" + ask + "/status", Map.of("status", "DONE")).expect(204);
        assertThat(notices(approver)).contains("Próxima etapa de Curto: Aprovar");
        c.post("/api/tasks/" + approve + "/status", Map.of("status", "DONE")).expect(422);
        c.post("/api/tasks/" + approve + "/decision", Map.of("approved", true)).expect(403); // gerenciar não é decidir
        approver.post("/api/tasks/" + approve + "/decision", Map.of("approved", true)).expect(204);
        c.post("/api/tasks/" + close + "/status", Map.of("status", "DONE")).expect(204);
        assertThat(c.get("/api/processes/" + id).get("process").get("status").asString()).isEqualTo("DONE");
        assertThat(c.get("/api/processes?closed=true&employee=" + person)).hasSize(1);
        assertThat(approver.get("/api/processes?closed=true")).hasSize(1);

        var second = id(c.post("/api/processes", start).expect(201).body());
        var step = id(c.get("/api/processes/" + second).get("steps").get(1));
        approver.post("/api/tasks/" + step + "/decision", Map.of("approved", false)).expect(422);
        approver.post("/api/tasks/" + step + "/decision", Map.of("approved", false, "comment", "Sem verba")).expect(204);
        var rejected = c.get("/api/processes/" + second);
        assertThat(rejected.get("process").get("status").asString()).isEqualTo("REJECTED");
        assertThat(rejected.get("steps").get(2).get("status").asString()).isEqualTo("CANCELLED");
        c.post("/api/tasks/" + id(rejected.get("steps").get(0)) + "/status", Map.of("status", "DOING")).expect(409);
    }

    @Test
    void modelosPadraoEIsolamento() {
        var c = newCompany();
        assertThat(c.get("/api/process-templates")).hasSize(6);
        var id = id(c.post("/api/processes", Map.of("templateId", template(c, "Desligamento"))).expect(201).body());
        var other = newCompany();
        other.call("GET", "/api/processes/" + id, null).expect(404);
        other.post("/api/processes/" + id + "/cancel", null).expect(404);
        other.post("/api/processes", Map.of("templateId", template(c, "Admissão"))).expect(422);
        other.post("/api/tasks", Map.of("title", "x", "assigneeId", me(c))).expect(422);
        member(c, "Consulta").call("GET", "/api/tasks", null).expect(403);
        member(c, "Analista").post("/api/processes", Map.of("templateId", template(c, "Admissão"))).expect(403);
        c.post("/api/processes/" + id + "/cancel", null).expect(204);
        assertThat(c.get("/api/tasks?scope=all").get("total").asInt()).isZero();
    }

    @Test
    void nomeDoColaboradorSegueARestricaoDeQuemVe() {
        var c = newCompany();
        UUID it = c.structure("DEPARTMENTS", "TI"), hr = c.structure("DEPARTMENTS", "RH");
        var person = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Ana TI", "DEPARTMENT", it.toString()));
        var manager = newUser(c, Map.of("roleId", c.role("Gestor"), "departmentIds", List.of(hr), "name", "Gestora RH"));
        var id = task(c, "Avaliar", me(manager), Map.of("employeeId", person));
        assertThat(detail(manager, id).toString()).doesNotContain("Ana TI", person.toString());
        manager.post("/api/tasks", Map.of("title", "x", "employeeId", person)).expect(422);
        assertThat(detail(c, id).get("task").get("employee").asString()).isEqualTo("Ana TI");
    }

    @Test
    void lembreteDePrazoNaoSeRepete() {
        var c = newCompany();
        task(c, "Vencida", me(c), Map.of("dueOn", TODAY.minusDays(3).toString()));
        task(c, "Longe", me(c), Map.of("dueOn", TODAY.plusDays(9).toString()));
        for (int i = 0; i < 2; i++) db.sql("select notify_due_tasks()").query().listOfRows();
        var items = c.get("/api/notifications").get("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("text").asString()).isEqualTo("Atrasada: Vencida");
    }
}
