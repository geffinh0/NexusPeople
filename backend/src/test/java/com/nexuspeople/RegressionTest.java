package com.nexuspeople;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

/** Situações que o uso simulado de um setor inteiro mostrou que davam errado. */
class RegressionTest extends IntegrationTest {
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Sao_Paulo"));

    private Client member(Client c, String role) { return newUser(c, Map.of("roleId", c.role(role), "name", role + " " + UUID.randomUUID())); }

    private static UUID me(Client c) { return UUID.fromString(c.get("/api/session").get("user").get("id").asString()); }

    private static UUID template(Client c, String name) {
        for (var t : c.get("/api/process-templates")) if (t.get("name").asString().equals(name)) return id(t);
        throw new AssertionError(name);
    }

    private static UUID category(Client c, String name) {
        for (var x : c.get("/api/document-categories")) if (x.get("name").asString().equals(name)) return id(x);
        throw new AssertionError(name);
    }

    private Response attach(Client c, Map<String, ?> fields) {
        try {
            var request = MockMvcRequestBuilders.multipart("/api/documents").file(new MockMultipartFile("file", "a.pdf", null, "%PDF-1".getBytes()));
            fields.forEach((k, v) -> request.param(k, v.toString()));
            var response = mvc.perform(request.with(csrf()).cookie(c.session)).andReturn().getResponse();
            String text = response.getContentAsString(StandardCharsets.UTF_8);
            return new Response(response.getStatus(), text.isBlank() ? null : json.readTree(text), null);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void custoNaoDeixaDescobrirOSalarioDeUmaPessoa() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        UUID big = c.structure("DEPARTMENTS", "Loja"), small = c.structure("DEPARTMENTS", "TI"), unit = c.structure("UNITS", "Centro");
        for (int i = 0; i < 4; i++) c.person(manual, Map.of("FULL_NAME", "Loja " + i, "DEPARTMENT", big, "UNIT", unit, "SALARY", "1000"));
        c.person(manual, Map.of("FULL_NAME", "Lia", "DEPARTMENT", small, "UNIT", unit, "SALARY", "7777"));
        assertThat(c.get("/api/analytics/payroll?department=" + big).get("hidden").isNull()).isFalse();
        var one = c.get("/api/analytics/payroll?department=" + small);
        assertThat(one.get("hidden").asString()).isEqualTo("SMALL");
        assertThat(c.get("/api/analytics/payroll?unit=" + unit).get("hidden").asString()).isEqualTo("UNIT");
        assertThat(one.toString() + c.get("/api/analytics/payroll")).doesNotContain("7777");
    }

    @Test
    void folhaImportadaValeNaCompetenciaDela() {
        var c = newCompany();
        var folha = c.newSource("Folha");
        var now = YearMonth.now(ZoneId.of("America/Sao_Paulo"));
        payroll(c, folha, "Nome;Matrícula;Admissão;Salário\nAna;1;10/01/2024;1000\nBeto;2;10/01/2024;1000\nCaio;3;10/01/2024;1000\n", now.minusMonths(1));
        payroll(c, folha, "Nome;Matrícula;Admissão;Salário\nAna;1;10/01/2024;1000\nBeto;2;10/01/2024;1000\nCaio;3;10/01/2024;4000\n", now);
        c.post("/api/months", Map.of("month", now.minusMonths(1).toString())).expect(204);
        c.post("/api/months", Map.of("month", now.toString())).expect(204);
        var months = c.get("/api/months");
        assertThat(months.get(0).get("payroll").get("total").asInt()).isEqualTo(6000);
        assertThat(months.get(1).get("payroll").get("total").asInt()).as("o reajuste deste mês não entra no anterior").isEqualTo(3000);
        assertThat(months.get(1).get("payroll").get("estimated").asInt()).isZero();
    }

    @Test
    void folhaAntigaSoAlimentaOHistorico() {
        var c = newCompany();
        var folha = c.newSource("Folha");
        var now = YearMonth.now(ZoneId.of("America/Sao_Paulo"));
        payroll(c, folha, "Nome;Matrícula;Admissão;Demissão;Salário\nAna;1;10/01/2020;;5000\nBeto;2;10/01/2020;;5000\nCaio;3;10/01/2020;;5000\nDora;4;10/01/2020;" + now.atDay(1).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")) + ";5000\n", now);
        payroll(c, folha, "Nome;Matrícula;Admissão;Demissão;Salário\nAna Velha;1;10/01/2020;;3000\nBeto;2;10/01/2020;;3000\nCaio;3;10/01/2020;;3000\nDora;4;10/01/2020;;3000\nEva;5;10/01/2020;;3000\n", now.minusMonths(1));
        var people = c.get("/api/people");
        assertThat(people.get("total").asInt()).as("folha antiga não cadastra").isEqualTo(4);
        assertThat(people.toString()).contains("TERMINATED").doesNotContain("Ana Velha");
        assertThat(c.get("/api/analytics/payroll").get("total").asInt()).isEqualTo(15000);
        c.post("/api/months", Map.of("month", now.minusMonths(1).toString())).expect(204);
        assertThat(c.get("/api/months").get(0).get("payroll").get("total").asInt()).as("Dora ainda trabalhava").isEqualTo(12000);
        var run = c.get("/api/imports").get(0);
        assertThat(run.get("updated").asInt()).isEqualTo(4);
        assertThat(run.get("skipped").asInt()).isEqualTo(1);
    }

    private void payroll(Client c, UUID source, String csv, YearMonth month) {
        var id = id(c.upload(source, "folha.csv", csv.getBytes(StandardCharsets.UTF_8)).expect(201).body());
        var body = new HashMap<String, Object>();
        body.put("options", null);
        body.put("only", null);
        body.put("page", 0);
        body.put("referenceMonth", month.toString());
        var options = c.post("/api/imports/" + id + "/preview", body).expect(200).body().get("options");
        c.post("/api/imports/" + id + "/run", Map.of("options", options, "saveTemplate", true, "referenceMonth", month.toString())).expect(204);
        for (int i = 0; i < 100 && List.of("DRAFT", "RUNNING", "PENDING").contains(c.get("/api/imports/" + id).get("status").asString()); i++) {
            try { Thread.sleep(50); } catch (InterruptedException e) { throw new IllegalStateException(e); }
        }
    }

    @Test
    void aprovarEPermissaoPropriaEOPedidoTemConversa() {
        var c = newCompany();
        var asker = member(c, "Analista");
        var steps = List.of(Map.of("title", "Conferir", "days", 1, "approval", false, "assigneeId", me(c)), Map.of("title", "Autorizar", "days", 2, "approval", true, "assigneeId", me(asker)));
        c.post("/api/process-templates", Map.of("name", "Ajuste", "active", true, "steps", steps)).expect(422);
        c.post("/api/tasks", Map.of("title", "Autorizar", "approval", true, "assigneeId", me(asker))).expect(422);
        for (var p : asker.get("/api/tasks/people")) if (UUID.fromString(p.get("id").asString()).equals(me(asker))) assertThat(p.get("decides").asBoolean()).isFalse();

        c.put("/api/process-templates/" + template(c, "Férias"), Map.of("name", "Férias", "active", true, "requestAssigneeId", me(c),
                "steps", List.of(Map.of("title", "Aprovar", "days", 2, "approval", true)))).expect(204);
        var ask = Map.of("templateId", template(c, "Férias"));
        var first = id(asker.post("/api/requests", ask).expect(201).body());
        asker.post("/api/processes/" + first + "/comments", Map.of("body", "Pode ser em julho?")).expect(204);
        assertThat(c.get("/api/notifications").toString()).contains("escreveu em Férias");
        c.post("/api/processes/" + first + "/comments", Map.of("body", "Pode.")).expect(204);
        assertThat(asker.get("/api/processes/" + first).get("comments")).hasSize(2);
        member(c, "Gestor").post("/api/processes/" + first + "/comments", Map.of("body", "x")).expect(404);
        assertThat(asker.get("/api/processes/" + first).get("canWithdraw").asBoolean()).isTrue();
        c.post("/api/requests/" + first + "/withdraw", null).expect(404); // não é de quem gerencia
        asker.post("/api/requests/" + first + "/withdraw", null).expect(204);

        var second = id(asker.post("/api/requests", ask).expect(201).body());
        c.post("/api/tasks/" + id(c.get("/api/processes/" + second).get("steps").get(0)) + "/decision", Map.of("approved", false, "comment", "Período cheio")).expect(204);
        var seen = asker.get("/api/processes/" + second);
        assertThat(seen.get("decisions").get(0).get("body").asString()).isEqualTo("Aprovar: Período cheio");
        assertThat(seen.get("canWithdraw").asBoolean()).isFalse();
        asker.post("/api/requests/" + second + "/withdraw", null).expect(404);
    }

    @Test
    void prazoAcompanhaADataDaPessoaMenosOAlteradoAMao() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        var lia = c.person(manual, Map.of("FULL_NAME", "Lia", "HIRED_ON", "2027-02-01"));
        c.post("/api/process-templates", Map.of("name", "Entrada", "active", true, "steps", List.of(
                Map.of("title", "Crachá", "days", 2, "approval", false, "anchor", "HIRED_ON"), Map.of("title", "Uniforme", "days", 2, "approval", false, "anchor", "HIRED_ON"),
                Map.of("title", "Recibo", "days", 5, "approval", false, "anchor", "HIRED_ON", "strict", true)))).expect(201);
        var process = id(c.post("/api/processes", Map.of("templateId", template(c, "Entrada"), "startOn", "2027-01-04", "employeeId", lia)).expect(201).body());
        var steps = c.get("/api/processes/" + process).get("steps");
        assertThat(steps.get(2).get("dueOn").asString()).as("06/02 é sábado e o prazo não pode passar").isEqualTo("2027-02-05");
        c.put("/api/tasks/" + id(steps.get(1)), Map.of("title", "Uniforme", "dueOn", "2027-02-10", "assigneeId", me(c), "employeeId", lia)).expect(204);
        c.put("/api/people/" + lia + "/values", Map.of("sourceId", manual, "values", Map.of("HIRED_ON", "2027-02-15"))).expect(200);
        steps = c.get("/api/processes/" + process).get("steps");
        assertThat(steps.get(0).get("dueOn").asString()).isEqualTo("2027-02-17");
        assertThat(steps.get(1).get("dueOn").asString()).isEqualTo("2027-02-10");
    }

    @Test
    void envioRepetidoNaoGravaDuasVezes() throws Exception {
        var c = newCompany();
        String key = UUID.randomUUID().toString();
        for (int expected : new int[] {201, 409}) {
            var status = mvc.perform(MockMvcRequestBuilders.post("/api/tasks").with(csrf()).cookie(c.session).header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Uma vez\"}")).andReturn().getResponse().getStatus();
            assertThat(status).isEqualTo(expected);
        }
        assertThat(c.get("/api/tasks?scope=all").get("total").asInt()).isEqualTo(1);
    }

    @Test
    void recusadoPodeSerCorrigidoEReenviado() throws Exception {
        var c = newCompany();
        String key = UUID.randomUUID().toString();
        for (var step : List.of(Map.entry("{\"title\":\"x\",\"employeeId\":\"" + UUID.randomUUID() + "\"}", 422), Map.entry("{\"title\":\"x\"}", 201))) {
            assertThat(mvc.perform(MockMvcRequestBuilders.post("/api/tasks").with(csrf()).cookie(c.session).header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON).content(step.getKey())).andReturn().getResponse().getStatus()).isEqualTo(step.getValue());
        }
    }

    @Test
    void quemSoAnexaNaoMexeNoDosOutrosEDocumentoExigidoNaoSome() {
        var c = newCompany();
        c.post("/api/roles", Map.of("name", "Arquivo", "permissions", List.of("PEOPLE_VIEW", "DOCUMENTS_VIEW", "DOCUMENTS_ATTACH"))).expect(201);
        var clerk = member(c, "Arquivo");
        var lia = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Lia"));
        UUID contract = category(c, "Contrato de trabalho");
        var mine = id(attach(clerk, Map.of("employeeId", lia, "categoryId", contract, "title", "Meu")).expect(201).body());
        var other = id(attach(c, Map.of("employeeId", lia, "categoryId", category(c, "Outros"), "title", "Do RH")).expect(201).body());
        clerk.call("DELETE", "/api/documents/" + other, null).expect(403);

        c.post("/api/process-templates", Map.of("name", "Contratar", "active", true, "requiredDocuments", List.of(contract), "steps", List.of(Map.of("title", "Assinar", "days", 0, "approval", false)))).expect(201);
        var process = id(c.post("/api/processes", Map.of("templateId", template(c, "Contratar"), "employeeId", lia)).expect(201).body());
        c.post("/api/tasks/" + id(c.get("/api/processes/" + process).get("steps").get(0)) + "/status", Map.of("status", "DONE")).expect(204);
        clerk.call("DELETE", "/api/documents/" + mine, null).expect(409);
        attach(c, Map.of("employeeId", lia, "categoryId", contract, "title", "Outro")).expect(201);
        clerk.call("DELETE", "/api/documents/" + mine, null).expect(204);

        assertThat(clerk.get("/api/documents/missing").get("hidden").asInt()).isZero();
        c.put("/api/document-categories/" + category(c, "Atestado médico"), Map.of("name", "Atestado médico", "restricted", true, "required", true, "active", true)).expect(204);
        assertThat(clerk.get("/api/documents/missing").get("hidden").asInt()).isEqualTo(1);
    }

    @Test
    void contratacaoPodeSerDesfeitaEQuemVoltaUsaOMesmoCadastro() {
        var c = newCompany();
        var vacancy = id(c.post("/api/vacancies", Map.of("title", "Caixa", "openings", 1, "status", "OPEN")).expect(201).body());
        var lia = id(c.post("/api/vacancies/" + vacancy + "/candidates", Map.of("name", "Lia Dias", "email", "lia@exemplo.test")).expect(201).body());
        c.post("/api/vacancies/" + vacancy + "/candidates", Map.of("name", "X", "phone", "ligar depois")).expect(422);
        c.post("/api/candidates/" + lia + "/hire", Map.of("hiredOn", TODAY.plusYears(9))).expect(422);
        var hired = c.post("/api/candidates/" + lia + "/hire", Map.of("hiredOn", TODAY.plusDays(9), "templateId", template(c, "Admissão"))).expect(200).body();
        c.post("/api/candidates/" + lia + "/undo-hire", null).expect(200);
        assertThat(c.get("/api/people/" + hired.get("employeeId").asString()).get("status").asString()).isEqualTo("WITHDRAWN");
        assertThat(c.get("/api/processes/" + hired.get("processId").asString()).get("process").get("status").asString()).isEqualTo("CANCELLED");
        assertThat(c.get("/api/vacancies/" + vacancy).get("vacancy").get("status").asString()).isEqualTo("OPEN");

        var rui = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Rui Reis", "HIRED_ON", TODAY.minusYears(2), "TERMINATED_ON", TODAY.minusYears(1), "STATUS", "TERMINATED"));
        var back = id(c.post("/api/vacancies/" + vacancy + "/candidates", Map.of("name", "Rui Reis")).expect(201).body());
        c.post("/api/candidates/" + back + "/hire", Map.of("hiredOn", TODAY.minusYears(1).minusDays(3), "employeeId", rui)).expect(422);
        c.post("/api/candidates/" + back + "/hire", Map.of("hiredOn", TODAY, "employeeId", rui)).expect(200);
        assertThat(c.get("/api/people/" + rui).get("status").asString()).isEqualTo("ACTIVE");
        assertThat(db_periods(c, rui)).as("o vínculo anterior continua no histórico").isEqualTo(1);
        c.post("/api/candidates/" + back + "/undo-hire", null).expect(409);
    }

    private long db_periods(Client c, UUID person) {
        UUID tenant = UUID.fromString(c.get("/api/session").get("tenantId").asString());
        return tx.execute(t -> { scope.enter(null, tenant, false); return db.sql("select count(*) from employee_period where employee_id = :id").param("id", person).query(Long.class).single(); });
    }
}
