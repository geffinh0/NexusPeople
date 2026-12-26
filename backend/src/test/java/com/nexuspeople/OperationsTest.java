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
    void substitutoDecideNoPeriodoMasNuncaOProprioPedido() {
        var c = newCompany();
        var approver = member(c, "Gestor");
        var cover = member(c, "Gestor");
        var analyst = member(c, "Analista");
        var today = TODAY.toString();
        var before = task(c, "Aprovar compra", me(approver), Map.of("approval", true));
        cover.call("GET", "/api/tasks/" + before, null).expect(404);

        var period = Map.of("substituteId", me(cover), "startsOn", today, "endsOn", TODAY.plusDays(10).toString());
        cover.put("/api/substitutes/" + me(approver), period).expect(403); // ninguém se indica no lugar de outra pessoa
        approver.put("/api/substitutes/" + me(approver), Map.of("substituteId", me(analyst), "startsOn", today, "endsOn", today)).expect(422);
        approver.put("/api/substitutes/" + me(approver), Map.of("substituteId", me(approver), "startsOn", today, "endsOn", today)).expect(422);
        approver.put("/api/substitutes/" + me(approver), period).expect(204);
        assertThat(notices(cover)).contains("Você decide as aprovações de");
        assertThat(cover.get("/api/tasks/summary").get("approvals").asInt()).isEqualTo(1);
        assertThat(cover.get("/api/tasks").toString()).contains("Aprovar compra");
        assertThat(detail(cover, before).get("covering").asBoolean()).isTrue();
        cover.post("/api/tasks/" + before + "/decision", Map.of("approved", true)).expect(204);
        assertThat(detail(cover, before).get("events").toString()).contains("No lugar de ");
        assertThat(c.get("/api/audit").toString()).contains("insteadOf", "SUBSTITUTE_SET");

        var own = id(cover.post("/api/tasks", Map.of("title", "Pedido do substituto", "assigneeId", me(approver), "approval", true)).expect(201).body());
        cover.post("/api/tasks/" + own + "/decision", Map.of("approved", true)).expect(409);
        var next = task(c, "Aprovar viagem", me(approver), Map.of("approval", true));
        assertThat(notices(cover)).contains("No lugar de ", "Aprovar viagem");
        var plain = task(c, "Conferir sala", me(approver), Map.of());
        cover.call("GET", "/api/tasks/" + plain, null).expect(404); // só aprovações
        approver.call("DELETE", "/api/substitutes/" + me(approver), null).expect(204);
        cover.post("/api/tasks/" + next + "/decision", Map.of("approved", true)).expect(404);
        assertThat(detail(cover, before).get("task").get("decision").asString()).as("o que decidiu continua à vista").isEqualTo("APPROVED");
        // Período futuro ainda não vale; quem gerencia pode indicar por quem faltou.
        c.put("/api/substitutes/" + me(approver), Map.of("substituteId", me(cover), "startsOn", TODAY.plusDays(1).toString(), "endsOn", TODAY.plusDays(2).toString())).expect(204);
        cover.call("GET", "/api/tasks/" + next, null).expect(404);
        assertThat(cover.get("/api/substitutes")).hasSize(1);
        assertThat(newCompany().get("/api/substitutes")).isEmpty();
    }

    @Test
    void aprovacaoNaoSePulaECampoRestritoSoApareceParaQuemDecide() {
        var c = newCompany();
        var approver = member(c, "Gestor");
        var worker = member(c, "Analista");
        var person = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Lia Dias"));
        c.post("/api/process-templates", Map.of("name", "Promoção", "active", true,
                "fields", List.of(Map.of("label", "Zona", "required", false), Map.of("label", "Novo salário", "required", true, "restricted", true)),
                "steps", List.of(Map.of("title", "Avaliar", "days", 0, "approval", false, "assigneeId", me(worker)),
                        Map.of("title", "Aprovar", "days", 1, "approval", true, "assigneeId", me(approver)),
                        Map.of("title", "Registrar", "days", 2, "approval", false, "assigneeId", me(worker)),
                        Map.of("title", "Arquivar", "days", 2, "approval", false, "assigneeId", me(approver))))).expect(201);
        var start = new HashMap<String, Object>(Map.of("templateId", template(c, "Promoção"), "employeeId", person, "fields", Map.of("Zona", "Sul", "Novo salário", "7000")));
        var id = id(c.post("/api/processes", start).expect(201).body());
        c.post("/api/processes", start).expect(409);
        start.put("repeat", true);
        c.post("/api/processes/" + id(c.post("/api/processes", start).expect(201).body()) + "/cancel", null).expect(204);
        assertThat(notices(worker)).contains("Processo cancelado: Promoção");

        var steps = c.get("/api/processes/" + id).get("steps");
        UUID evaluate = id(steps.get(0)), approve = id(steps.get(1));
        assertThat(worker.get("/api/processes/" + id).toString()).contains("Sul").doesNotContain("7000");
        assertThat(detail(worker, evaluate).toString()).doesNotContain("7000");
        assertThat(detail(approver, approve).get("process").get("fields").toString()).as("na ordem do modelo").isEqualTo("{\"Zona\":\"Sul\",\"Novo salário\":\"7000\"}");
        assertThat(detail(approver, approve).get("process").get("openBefore").toString()).contains("Avaliar");
        assertThat(worker.get("/api/processes/" + id).get("steps").get(1).get("canOpen").asBoolean()).isFalse();

        c.post("/api/tasks/" + approve + "/status", Map.of("status", "CANCELLED")).expect(422);
        approver.post("/api/tasks/" + approve + "/decision", Map.of("approved", true)).expect(204);
        assertThat(notices(worker)).contains("Promoção");
        assertThat(notices(member(c, "Consulta"))).doesNotContain("Lia");
    }

    @Test
    void pedidoAoRhVaiParaQuemOModeloDefine() {
        var c = newCompany();
        var asker = member(c, "Analista");
        assertThat(asker.get("/api/requests")).isEmpty();
        UUID vacation = template(c, "Férias");
        asker.post("/api/requests", Map.of("templateId", vacation)).expect(422);
        c.call("PUT", "/api/process-templates/" + vacation, Map.of("name", "Férias", "active", true, "requestAssigneeId", me(c),
                "steps", List.of(Map.of("title", "Conferir", "days", 1, "approval", false), Map.of("title", "Aprovar", "days", 2, "approval", true)))).expect(204);
        assertThat(asker.get("/api/requests")).hasSize(1);
        var id = id(asker.post("/api/requests", Map.of("templateId", vacation)).expect(201).body());
        var mine = asker.get("/api/processes/" + id);
        assertThat(mine.get("steps").get(1).get("assigneeId").asString()).isEqualTo(me(c).toString());
        asker.call("POST", "/api/tasks/" + id(mine.get("steps").get(0)) + "/status", Map.of("status", "DONE")).expect(404);
        assertThat(asker.get("/api/processes?mine=true")).hasSize(1);
        assertThat(notices(c)).contains("2 etapas são suas");
    }

    @Test
    void prazosSeguemAAdmissaoECaemEmDiaUtil() {
        var c = newCompany();
        var person = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Lia", "HIRED_ON", "2027-02-01"));
        c.post("/api/process-templates", Map.of("name", "Entrada", "active", true, "steps", List.of(
                Map.of("title", "Exame", "days", -2, "approval", false, "anchor", "HIRED_ON"), Map.of("title", "Avaliação", "days", 5, "approval", false, "anchor", "HIRED_ON")))).expect(201);
        var id = id(c.post("/api/processes", Map.of("templateId", template(c, "Entrada"), "startOn", "2027-01-04")).expect(201).body());
        c.call("PUT", "/api/processes/" + id + "/employee", Map.of("employeeId", person)).expect(204);
        assertThat(c.get("/api/processes/" + id).get("process").get("employee").asString()).isEqualTo("Lia");
        var dated = id(c.post("/api/processes", Map.of("templateId", template(c, "Entrada"), "startOn", "2027-01-04", "employeeId", person, "repeat", true)).expect(201).body());
        var steps = c.get("/api/processes/" + dated).get("steps");
        assertThat(steps.get(0).get("dueOn").asString()).as("30/01 é sábado").isEqualTo("2027-01-29");
        assertThat(steps.get(1).get("dueOn").asString()).as("06/02 é sábado").isEqualTo("2027-02-08");
        assertThat(db.sql("select easter(2027)::text || business_day('2027-03-26')::text || nth_business_day('2027-01-15', 5)::text").query(String.class).single())
                .isEqualTo("2027-03-28false2027-01-08");
    }

    @Test
    void cancelarOcorrenciaNaoEncerraASerieESubtarefasNaoSeAtropelam() {
        var c = newCompany();
        var id = task(c, "Conferir", me(c), Map.of("dueOn", TODAY.toString(), "recurrence", "WEEKLY",
                "items", List.of(Map.of("text", "a", "done", false), Map.of("text", "b", "done", false))));
        c.post("/api/tasks/" + id + "/items/0", Map.of("text", "a", "done", true)).expect(204);
        c.post("/api/tasks/" + id + "/items/1", Map.of("text", "b", "done", true)).expect(204);
        c.post("/api/tasks/" + id + "/items/1", Map.of("text", "a", "done", true)).expect(409);
        assertThat(detail(c, id).get("task").get("itemsDone").asInt()).isEqualTo(2);
        c.post("/api/tasks/" + id + "/status", Map.of("status", "CANCELLED")).expect(204);
        var next = c.get("/api/tasks").get("items");
        assertThat(next).hasSize(1);
        c.post("/api/tasks/" + id(next.get(0)) + "/status", Map.of("status", "CANCELLED", "stop", true)).expect(204);
        assertThat(c.get("/api/tasks").get("total").asInt()).isZero();
        assertThat(c.get("/api/tasks/workload")).isEmpty();
    }

    @Test
    void processoSemNenhumaEtapaFeitaNaoContaComoConcluido() {
        var c = newCompany();
        c.post("/api/process-templates", Map.of("name", "Uma", "active", true, "steps", List.of(Map.of("title", "x", "days", 0, "approval", false)))).expect(201);
        var id = id(c.post("/api/processes", Map.of("templateId", template(c, "Uma"))).expect(201).body());
        c.post("/api/tasks/" + id(c.get("/api/processes/" + id).get("steps").get(0)) + "/status", Map.of("status", "CANCELLED")).expect(204);
        assertThat(c.get("/api/processes/" + id).get("process").get("status").asString()).isEqualTo("CANCELLED");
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
