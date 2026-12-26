package com.nexuspeople;

import com.nexuspeople.automation.AutomationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AutomationTest extends IntegrationTest {
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Sao_Paulo"));
    @Autowired AutomationService automations;

    private static Map<String, Object> rule(String trigger, Map<String, ?> config, Map<String, ?>... actions) {
        return new HashMap<>(Map.of("name", "Regra", "active", true, "trigger", trigger, "config", config, "actions", List.of(actions)));
    }

    private static Map<String, Object> newTask(String title) { return Map.of("type", "CREATE_TASK", "text", title, "days", 2); }
    private static UUID create(Client c, Map<String, Object> rule) { return id(c.post("/api/automations", rule).expect(201).body()); }
    private static JsonNode tasks(Client c) { return c.get("/api/tasks?scope=all").get("items"); }
    private static JsonNode runs(Client c, UUID id) { return c.get("/api/automations/" + id + "/runs"); }

    @Test
    void pessoaNovaCriaTarefaUmaVezEComCondicao() {
        var c = newCompany();
        UUID it = c.structure("DEPARTMENTS", "TI"), manual = c.source("Cadastro manual");
        c.person(manual, Map.of("FULL_NAME", "Antes da regra", "DEPARTMENT", it.toString()));
        var id = create(c, rule("EMPLOYEE_CREATED", Map.of("department", it), newTask("Preparar equipamento")));
        var ana = c.person(manual, Map.of("FULL_NAME", "Ana", "DEPARTMENT", it.toString()));
        c.person(manual, Map.of("FULL_NAME", "Beto"));
        automations.run();
        automations.run();
        assertThat(tasks(c)).hasSize(1);
        var task = tasks(c).get(0);
        assertThat(task.get("employeeId").asString()).isEqualTo(ana.toString());
        assertThat(task.get("dueOn").asString()).isEqualTo(db.sql("select to_business_day(brazil_today() + 2, 1)::text").query(String.class).single());
        assertThat(runs(c, id)).hasSize(1);
        assertThat(runs(c, id).get(0).get("status").asString()).isEqualTo("DONE");
    }

    @Test
    void mudancaDeSituacaoIniciaProcessoECadastroNovoNaoContaComoMudanca() {
        var c = newCompany();
        UUID template = null;
        for (var t : c.get("/api/process-templates")) if (t.get("name").asString().equals("Desligamento")) template = id(t);
        create(c, rule("EMPLOYEE_CHANGED", Map.of("field", "STATUS", "status", "TERMINATED"), Map.of("type", "START_PROCESS", "templateId", template)));
        var manual = c.source("Cadastro manual");
        c.person(manual, Map.of("FULL_NAME", "Já saiu", "STATUS", "TERMINATED"));
        var leaving = c.person(manual, Map.of("FULL_NAME", "Vai sair"));
        automations.run();
        assertThat(c.get("/api/processes")).isEmpty();
        c.call("PUT", "/api/people/" + leaving + "/values", Map.of("sourceId", manual, "values", Map.of("STATUS", "TERMINATED"))).expect(200);
        automations.run();
        assertThat(c.get("/api/processes")).hasSize(1);
        assertThat(c.get("/api/processes").get(0).get("employeeId").asString()).isEqualTo(leaving.toString());
    }

    @Test
    void dataDeReferenciaDisparaUmaVez() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        c.person(manual, Map.of("FULL_NAME", "Experiência", "HIRED_ON", TODAY.minusDays(45).toString()));
        c.person(manual, Map.of("FULL_NAME", "Antiga", "HIRED_ON", TODAY.minusDays(46).toString()));
        var id = create(c, rule("EMPLOYEE_DATE", Map.of("field", "HIRED_ON", "days", 45), newTask("Avaliar experiência")));
        automations.run();
        automations.run();
        assertThat(tasks(c)).hasSize(1);
        c.call("PUT", "/api/automations/" + id, rule("EMPLOYEE_DATE", Map.of("field", "HIRED_ON", "days", 45), newTask("Avaliar"))).expect(200);
        automations.run();
        assertThat(tasks(c)).as("editar não repete").hasSize(1);
    }

    @Test
    void prazoDoCadastroDisparaEAvisaQuemJaPassou() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        c.person(manual, Map.of("FULL_NAME", "Ana", "MEDICAL_EXAM_DUE", TODAY.plusDays(30).toString()));
        c.person(manual, Map.of("FULL_NAME", "Beto", "MEDICAL_EXAM_DUE", TODAY.plusDays(10).toString()));
        var saved = c.post("/api/automations", rule("EMPLOYEE_DATE", Map.of("field", "MEDICAL_EXAM_DUE", "days", -30), newTask("Agendar exame"))).expect(201).body();
        assertThat(saved.get("past").asInt()).isEqualTo(1);
        automations.run();
        assertThat(tasks(c)).hasSize(1);
        assertThat(tasks(c).get(0).get("employee").asString()).isEqualTo("Ana");
        assertThat(c.get("/api/audit?action=TASK_CREATED").get(0).get("actorName").asString()).endsWith("(automático)");
    }

    @Test
    void todoMesIniciaOProcessoEFalhaPodeSerRepetida() {
        var c = newCompany();
        int nth = db.sql("select count(*) from generate_series(date_trunc('month', brazil_today()), brazil_today(), interval '1 day') d where business_day(d::date)").query(Integer.class).single();
        boolean business = db.sql("select business_day(brazil_today())").query(Boolean.class).single();
        UUID template = null;
        for (var t : c.get("/api/process-templates")) if (t.get("name").asString().equals("Fechamento de folha")) template = id(t);
        c.post("/api/automations", rule("MONTHLY", Map.of("days", 0), newTask("x"))).expect(422);
        if (business && nth <= 20) {
            create(c, rule("MONTHLY", Map.of("days", nth), Map.of("type", "START_PROCESS", "templateId", template)));
            automations.run();
            automations.run();
            assertThat(c.get("/api/processes")).hasSize(1);
            assertThat(c.get("/api/processes").get(0).get("name").asString()).startsWith("Fechamento de folha ");
        }
        var id = create(c, rule("EMPLOYEE_CREATED", Map.of(), Map.of("type", "START_PROCESS", "templateId", template)));
        var body = new HashMap<String, Object>(Map.of("name", "Fechamento de folha", "active", false, "steps", List.of(Map.of("title", "x", "days", 0, "approval", false))));
        c.call("PUT", "/api/process-templates/" + template, body).expect(204);
        c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Ana"));
        automations.run();
        assertThat(runs(c, id).get(0).get("status").asString()).isEqualTo("FAILED");
        body.put("active", true);
        body.put("fields", List.of(Map.of("label", "Mês", "required", true)));
        c.call("PUT", "/api/process-templates/" + template, body).expect(409);
        body.remove("fields");
        c.call("PUT", "/api/process-templates/" + template, body).expect(204);
        c.post("/api/automations/runs/" + id(runs(c, id).get(0)) + "/retry", null).expect(204);
        automations.run();
        assertThat(runs(c, id).get(0).get("status").asString()).isEqualTo("DONE");
    }

    @Test
    void cargaGrandeNaoViraMilharesDeTarefas() {
        var c = newCompany();
        var id = create(c, rule("EMPLOYEE_CREATED", Map.of(), newTask("x")));
        create(c, rule("IMPORT_DONE", Map.of(), Map.of("type", "NOTIFY", "text", "Chegou a folha", "users", List.of(UUID.fromString(c.get("/api/tasks/people").get(0).get("id").asString())))));
        var csv = new StringBuilder("Matrícula;Nome\n");
        for (int i = 0; i < 60; i++) csv.append(i).append(";Pessoa ").append(i).append('\n');
        var draft = id(c.upload(c.newSource("Folha"), "f.csv", csv.toString().getBytes(StandardCharsets.UTF_8)).expect(201).body());
        var preview = c.post("/api/imports/" + draft + "/preview", Map.of("page", 0)).expect(200).body();
        c.post("/api/imports/" + draft + "/run", Map.of("options", preview.get("options"), "saveTemplate", false)).expect(204);
        automations.run();
        assertThat(tasks(c)).isEmpty();
        assertThat(runs(c, id).get(0).get("status").asString()).isEqualTo("SKIPPED");
        assertThat(c.get("/api/notifications").toString()).contains("60 casos", "Chegou a folha", "/integracoes/importacoes/" + draft);
    }

    @Test
    void automacaoNovaNaoOlhaParaTras() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        var first = create(c, rule("EMPLOYEE_CREATED", Map.of(), newTask("Primeira")));
        c.person(manual, Map.of("FULL_NAME", "Lia"));
        var second = create(c, rule("EMPLOYEE_CREATED", Map.of(), newTask("Segunda")));
        automations.run();
        assertThat(runs(c, first)).hasSize(1);
        assertThat(runs(c, second)).as("Lia chegou antes da regra").isEmpty();
        c.person(manual, Map.of("FULL_NAME", "Rui"));
        automations.run();
        assertThat(runs(c, second)).hasSize(1);
    }

    @Test
    void tarefaAtrasadaEProcessoEncerrado() {
        var c = newCompany();
        var task = id(c.post("/api/tasks", Map.of("title", "Velha", "dueOn", TODAY.minusDays(1).toString())).expect(201).body());
        create(c, rule("TASK_OVERDUE", Map.of(), newTask("Cobrar")));
        create(c, rule("PROCESS_FINISHED", Map.of("result", "DONE"), newTask("Arquivar")));
        automations.run();
        automations.run();
        assertThat(tasks(c).toString()).contains("Cobrar");
        assertThat(tasks(c)).hasSize(2);
        c.post("/api/process-templates", Map.of("name", "P", "active", true, "steps", List.of(Map.of("title", "Única", "days", 0, "approval", false)))).expect(201);
        UUID template = null;
        for (var t : c.get("/api/process-templates")) if (t.get("name").asString().equals("P")) template = id(t);
        var process = id(c.post("/api/processes", Map.of("templateId", template)).expect(201).body());
        c.post("/api/tasks/" + id(c.get("/api/processes/" + process).get("steps").get(0)) + "/status", Map.of("status", "DONE")).expect(204);
        automations.run();
        assertThat(tasks(c).toString()).contains("Arquivar");
        assertThat(task).isNotNull();
    }

    @Test
    void ageComOAcessoDeQuemConfigurouEFicaNaEmpresa() {
        var c = newCompany();
        var hr = newUser(c, Map.of("roleId", c.role("RH"), "name", "Rute RH"));
        var id = create(hr, rule("EMPLOYEE_CREATED", Map.of(), newTask("x")));
        var other = newCompany();
        other.person(other.source("Cadastro manual"), Map.of("FULL_NAME", "De outra empresa"));
        automations.run();
        assertThat(runs(c, id)).isEmpty();
        assertThat(other.get("/api/automations")).isEmpty();
        other.call("DELETE", "/api/automations/" + id, null).expect(404);

        tx.executeWithoutResult(t -> {
            scope.enter(null, UUID.fromString(c.get("/api/session").get("tenantId").asString()), false);
            db.sql("update membership set status = 'DISABLED' where display_name = 'Rute RH'").update();
        });
        c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Nova"));
        automations.run();
        assertThat(tasks(c)).isEmpty();
        assertThat(runs(c, id).get(0).get("status").asString()).isEqualTo("FAILED");

        newUser(c, Map.of("roleId", c.role("Analista"))).call("GET", "/api/automations", null).expect(403);
        newUser(c, Map.of("roleId", c.role("RH"), "departmentIds", List.of(c.structure("DEPARTMENTS", "TI"))))
                .post("/api/automations", rule("EMPLOYEE_CREATED", Map.of(), newTask("x"))).expect(403);
        c.post("/api/automations", rule("EMPLOYEE_CHANGED", Map.of(), newTask("x"))).expect(422);
        c.post("/api/automations", rule("IMPORT_DONE", Map.of(), Map.of("type", "NOTIFY", "text", "x", "users", List.of(UUID.randomUUID())))).expect(422);
    }
}
