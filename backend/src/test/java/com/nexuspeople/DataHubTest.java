package com.nexuspeople;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DataHubTest extends IntegrationTest {

    private static void report(Client c, UUID person, UUID source, Map<String, ?> values) {
        c.put("/api/people/" + person + "/values", Map.of("sourceId", source, "values", values)).expect(204);
    }

    private static String current(JsonNode field) {
        for (var claim : field.get("claims")) if (claim.get("selected").asBoolean()) return claim.get("display").asString();
        return null;
    }

    @Test
    void fontesDivergentesNaoSeSobrescrevem() {
        var c = newCompany();
        var payroll = c.newSource("Folha");
        var time = c.newSource("Ponto");
        var person = c.person(payroll, Map.of("FULL_NAME", "Carla", "WORK_SCHEDULE", "44h"));

        report(c, person, time, Map.of("WORK_SCHEDULE", "40h"));
        var field = c.field(person, "WORK_SCHEDULE");
        assertThat(current(field)).isEqualTo("44h");
        assertThat(field.get("conflict").asBoolean()).isTrue();
        assertThat(field.get("claims")).hasSize(2);
        assertThat(c.get("/api/overview").get("conflicts").asInt()).isEqualTo(1);
        assertThat(c.get("/api/people?conflicts=true").get("total").asInt()).isEqualTo(1);

        c.post("/api/people/" + person + "/fields/WORK_SCHEDULE/resolve", Map.of("sourceId", time)).expect(204);
        field = c.field(person, "WORK_SCHEDULE");
        assertThat(current(field)).isEqualTo("40h");
        assertThat(field.get("conflict").asBoolean()).isFalse();

        // Confirmar o mesmo valor não reabre a decisão; um valor novo reabre.
        report(c, person, payroll, Map.of("WORK_SCHEDULE", "44h"));
        assertThat(c.field(person, "WORK_SCHEDULE").get("conflict").asBoolean()).isFalse();
        report(c, person, payroll, Map.of("WORK_SCHEDULE", "36h"));
        field = c.field(person, "WORK_SCHEDULE");
        assertThat(field.get("conflict").asBoolean()).isTrue();
        assertThat(current(field)).isEqualTo("40h");
    }

    @Test
    void fonteOficialPrevalece() {
        var c = newCompany();
        var payroll = c.newSource("Folha");
        var time = c.newSource("Ponto");
        var person = c.person(payroll, Map.of("FULL_NAME", "Davi", "WORK_SCHEDULE", "44h", "HIRED_ON", "2024-02-01"));
        report(c, person, time, Map.of("WORK_SCHEDULE", "40h"));

        c.put("/api/authorities/WORK_SCHEDULE", Map.of("sourceId", time)).expect(204);
        var field = c.field(person, "WORK_SCHEDULE");
        assertThat(current(field)).isEqualTo("40h");
        assertThat(field.get("conflict").asBoolean()).isFalse();

        report(c, person, payroll, Map.of("WORK_SCHEDULE", "30h"));
        assertThat(current(c.field(person, "WORK_SCHEDULE"))).isEqualTo("40h");
        c.post("/api/people/" + person + "/fields/WORK_SCHEDULE/resolve", Map.of("sourceId", payroll)).expect(409);

        // Se a oficial deixa de informar, vale o que restou.
        report(c, person, time, Map.of("WORK_SCHEDULE", ""));
        assertThat(current(c.field(person, "WORK_SCHEDULE"))).isEqualTo("30h");
    }

    @Test
    void dadosSensiveisFicamCifradosMascaradosEAuditados() {
        var c = newCompany();
        var source = c.source("Cadastro manual");
        var person = c.person(source, Map.of("FULL_NAME", "Elisa", "CPF", "529.982.247-25", "SALARY", "4500.5"));
        var tenant = UUID.fromString(c.get("/api/company").get("id").asString());

        List<String> stored = tx.execute(t -> {
            scope.enter(null, tenant, false);
            return db.sql("select value || compare_key from employee_claim where field in ('CPF', 'SALARY')").query(String.class).list();
        });
        assertThat(stored).hasSize(2).noneMatch(v -> v.contains("52998224725") || v.contains("4500"));
        assertThat(c.get("/api/people/" + person).toString()).doesNotContain("52998224725", "4500");
        assertThat(c.get("/api/people/" + person + "/history").toString()).doesNotContain("52998224725", "4500");

        var revealed = c.post("/api/people/" + person + "/sensitive", null).expect(200).body();
        assertThat(revealed.get("CPF").get(source.toString()).asString()).isEqualTo("52998224725");
        assertThat(revealed.get("SALARY").get(source.toString()).asString()).isEqualTo("4500.50");
        assertThat(c.get("/api/audit?action=SENSITIVE_VIEWED")).hasSize(1);
        assertThat(c.get("/api/audit").toString()).doesNotContain("52998224725");

        var analyst = newUser(c, Map.of("roleId", c.role("Analista")));
        analyst.post("/api/people/" + person + "/sensitive", null).expect(403);
        analyst.put("/api/people/" + person + "/values", Map.of("sourceId", source, "values", Map.of("SALARY", "1"))).expect(403);
    }

    @Test
    void sensiveisIguaisDeFontesDiferentesNaoDivergem() {
        var c = newCompany();
        var a = c.newSource("A");
        var b = c.newSource("B");
        var person = c.person(a, Map.of("FULL_NAME", "Fábio", "SALARY", "3000"));
        report(c, person, b, Map.of("SALARY", "3000.00"));
        assertThat(c.field(person, "SALARY").get("conflict").asBoolean()).isFalse();
        report(c, person, b, Map.of("SALARY", "3100"));
        assertThat(c.field(person, "SALARY").get("conflict").asBoolean()).isTrue();
    }

    @Test
    void cpfEIdentificadorExternoNaoSeRepetem() {
        var c = newCompany();
        var source = c.newSource("Folha");
        c.person(source, Map.of("FULL_NAME", "Gil", "CPF", "52998224725"));
        c.post("/api/people", Map.of("sourceId", source, "values", Map.of("FULL_NAME", "Gil 2", "CPF", "529.982.247-25"))).expect(409);
        assertThat(c.get("/api/people").get("total").asInt()).as("nada fica pela metade").isEqualTo(1);

        c.post("/api/people", Map.of("sourceId", source, "externalId", "123", "values", Map.of("FULL_NAME", "Hugo"))).expect(201);
        c.post("/api/people", Map.of("sourceId", source, "externalId", "123", "values", Map.of("FULL_NAME", "Hugo"))).expect(409);
        assertThat(c.get("/api/people?q=123").get("items").get(0).get("fullName").asString()).isEqualTo("Hugo");
    }

    @Test
    void valoresInvalidosSaoRecusadosComExplicacao() {
        var c = newCompany();
        var source = c.source("Cadastro manual");
        for (var values : List.of(Map.of("FULL_NAME", ""), Map.of("FULL_NAME", "I", "CPF", "111.111.111-11"),
                Map.of("FULL_NAME", "I", "HIRED_ON", "2024-02-31"), Map.of("FULL_NAME", "I", "SALARY", "-5"),
                Map.of("FULL_NAME", "I", "EMAIL", "sem-arroba"), Map.of("FULL_NAME", "I", "UNIT", UUID.randomUUID().toString()))) {
            var response = c.post("/api/people", Map.of("sourceId", source, "values", values)).expect(422);
            assertThat(response.body().get("detail").asString()).isNotBlank();
        }
    }

    @Test
    void restricaoPorDepartamentoValeParaListaDetalheEIndicadores() {
        var c = newCompany();
        var source = c.source("Cadastro manual");
        var finance = c.structure("DEPARTMENTS", "Financeiro");
        var it = c.structure("DEPARTMENTS", "TI");
        var mine = c.person(source, Map.of("FULL_NAME", "Júlia", "DEPARTMENT", finance));
        var other = c.person(source, Map.of("FULL_NAME", "Kaio", "DEPARTMENT", it));
        c.person(source, Map.of("FULL_NAME", "Sem departamento"));

        var analyst = newUser(c, Map.of("roleId", c.role("Analista"), "departmentIds", List.of(finance)));
        assertThat(analyst.get("/api/people").get("total").asInt()).isEqualTo(1);
        assertThat(analyst.get("/api/overview").get("active").asInt()).isEqualTo(1);
        analyst.get("/api/people/" + mine);
        analyst.call("GET", "/api/people/" + other, null).expect(404);
        analyst.call("GET", "/api/people/" + other + "/history", null).expect(404);
        analyst.put("/api/people/" + other + "/values", Map.of("sourceId", source, "values", Map.of("DEPARTMENT", finance))).expect(404);
        analyst.post("/api/people", Map.of("sourceId", source, "values", Map.of("FULL_NAME", "L", "DEPARTMENT", it))).expect(403);
        analyst.put("/api/people/" + mine + "/values", Map.of("sourceId", source, "values", Map.of("DEPARTMENT", it))).expect(403);
        assertThat(c.get("/api/people").get("total").asInt()).isEqualTo(3);
    }

    @Test
    void historicoGuardaOrigemEAplicacao() {
        var c = newCompany();
        var payroll = c.newSource("Folha");
        var time = c.newSource("Ponto");
        var person = c.person(payroll, Map.of("FULL_NAME", "Lia", "HIRED_ON", "2023-05-02"));
        report(c, person, time, Map.of("HIRED_ON", "2023-05-03"));
        var latest = c.get("/api/people/" + person + "/history").get(0);
        assertThat(latest.get("source").asString()).isEqualTo("Ponto");
        assertThat(latest.get("display").asString()).isEqualTo("2023-05-03");
        assertThat(latest.get("applied").asBoolean()).isFalse();
        assertThat(latest.get("actor").asString()).isEqualTo("Ana");
    }

    @Test
    void cnpjNumericoEAlfanumerico() {
        var c = newCompany();
        c.put("/api/company", Map.of("name", "N", "taxId", "12.ABC.345/01DE-35")).expect(204);
        c.put("/api/company", Map.of("name", "N", "taxId", "11.222.333/0001-81")).expect(204);
        c.put("/api/company", Map.of("name", "N", "taxId", "11.222.333/0001-80")).expect(422);
    }
}
