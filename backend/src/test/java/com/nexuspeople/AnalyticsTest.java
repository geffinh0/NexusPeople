package com.nexuspeople;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AnalyticsTest extends IntegrationTest {
    private UUID person(Client c, String name, String hired, String terminated, UUID department) {
        return c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", name, "HIRED_ON", hired, "TERMINATED_ON", terminated,
                "STATUS", terminated.isEmpty() ? "ACTIVE" : "TERMINATED", "DEPARTMENT", department == null ? "" : department.toString()));
    }

    private static JsonNode group(JsonNode a, String name) {
        for (var g : a.get("groups").get("DEPARTMENT")) if (name.equals(g.get("name").isNull() ? null : g.get("name").asString())) return g;
        throw new AssertionError(name);
    }

    @Test
    void movimentoRotatividadeEDetalhamento() {
        var c = newCompany();
        var it = c.structure("DEPARTMENTS", "TI");
        var hr = c.structure("DEPARTMENTS", "RH");
        person(c, "Antiga", "2020-01-10", "", it);
        person(c, "Saiu no fim de março", "2020-01-10", "2025-03-31", it);
        person(c, "Entrou e saiu", "2025-02-01", "2025-02-28", it);
        person(c, "Entrou", "2025-03-01", "", hr);
        c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Sem data"));
        c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Desligada sem data", "HIRED_ON", "2020-01-01", "STATUS", "TERMINATED"));

        var a = c.get("/api/analytics?from=2025-01&to=2025-03");
        var months = a.get("months");
        assertThat(months).hasSize(3);
        assertThat(months.get(0).get("closing").asInt()).isEqualTo(2);
        assertThat(months.get(1).get("hires").asInt()).isEqualTo(1);
        assertThat(months.get(1).get("terminations").asInt()).isEqualTo(1);
        assertThat(months.get(1).get("closing").asInt()).as("dia do desligamento já não conta").isEqualTo(2);
        assertThat(months.get(1).get("turnover").asDouble()).isEqualTo(50);
        assertThat(months.get(2).get("closing").asInt()).isEqualTo(2);
        assertThat(a.get("total").get("hires").asInt()).isEqualTo(2);
        assertThat(a.get("total").get("terminations").asInt()).isEqualTo(2);
        assertThat(a.get("undated").asInt()).isEqualTo(2);
        assertThat(group(a, "TI").get("closing").asInt()).isEqualTo(1);
        assertThat(group(a, "RH").get("hires").asInt()).isEqualTo(1);

        // Cada número abre exatamente os registros que o compõem.
        assertThat(c.get("/api/people?hiredFrom=2025-01-01&hiredTo=2025-03-31").get("total").asInt()).isEqualTo(2);
        assertThat(c.get("/api/people?terminatedFrom=2025-01-01&terminatedTo=2025-03-31&department=" + it).get("total").asInt()).isEqualTo(2);
        assertThat(c.get("/api/people?onDate=2025-03-31").get("total").asInt()).isEqualTo(2);
        assertThat(c.get("/api/people?undated=true").get("total").asInt()).isEqualTo(2);
        assertThat(c.get("/api/analytics?from=2025-01&to=2025-03&department=" + hr).get("total").get("closing").asInt()).isEqualTo(1);
        c.call("GET", "/api/analytics?from=2025-03&to=2025-01", null).expect(422);
        var future = c.get("/api/analytics?from=2025-01&to=2099-01").get("total").get("last").asString();
        assertThat(LocalDate.parse(future)).isBeforeOrEqualTo(LocalDate.now().plusDays(1));

        var manager = newUser(c, Map.of("roleId", c.role("Gestor"), "departmentIds", List.of(hr)));
        assertThat(manager.get("/api/analytics?from=2025-01&to=2025-03").get("total").get("closing").asInt()).isEqualTo(1);
        manager.call("GET", "/api/analytics/payroll", null).expect(403);
        assertThat(newCompany().get("/api/analytics?from=2025-01&to=2025-03").get("total").get("closing").asInt()).isZero();
    }

    @Test
    void custoSomaSoQuemEstaNoQuadro() {
        var c = newCompany();
        var it = c.structure("DEPARTMENTS", "TI");
        var manual = c.source("Cadastro manual");
        c.person(manual, Map.of("FULL_NAME", "A", "SALARY", "1000.50", "DEPARTMENT", it.toString()));
        c.person(manual, Map.of("FULL_NAME", "B", "SALARY", "2000", "DEPARTMENT", it.toString()));
        c.person(manual, Map.of("FULL_NAME", "C", "SALARY", "9000", "STATUS", "TERMINATED"));
        c.person(manual, Map.of("FULL_NAME", "D"));
        assertThat(c.get("/api/analytics/payroll").get("total").isNull()).as("duas pessoas: cada uma descobriria o salário da outra").isTrue();
        c.person(manual, Map.of("FULL_NAME", "E", "SALARY", "100", "DEPARTMENT", it.toString()));
        var alone = c.structure("DEPARTMENTS", "Diretoria");
        c.person(manual, Map.of("FULL_NAME", "F", "SALARY", "7000", "DEPARTMENT", alone.toString()));
        var p = c.get("/api/analytics/payroll");
        assertThat(p.get("total").asDouble()).isEqualTo(10100.5);
        assertThat(p.get("people").asInt()).isEqualTo(4);
        assertThat(p.get("departments")).as("um só na Diretoria: junta com o outro departamento").hasSize(1);
        assertThat(p.toString()).doesNotContain("Diretoria", "7000");
        var board = newUser(c, Map.of("roleId", c.role("Diretoria")));
        assertThat(board.get("/api/analytics/payroll").get("people").asInt()).isEqualTo(4);
        board.call("POST", "/api/people/" + board.get("/api/people").get("items").get(0).get("id").asString() + "/sensitive", null).expect(403);
        assertThat(p.get("withoutSalary").asInt()).isEqualTo(1);
    }

    @Test
    void relatorioListaAgrupaEExporta() {
        var c = newCompany();
        var it = c.structure("DEPARTMENTS", "TI");
        person(c, "=1+1", "2024-05-06", "", it);
        person(c, "Bia", "2024-05-06", "2025-01-01", it);
        person(c, "Caio", "2024-05-06", "", null);
        var list = c.post("/api/reports/run", Map.of("columns", List.of("FULL_NAME", "HIRED_ON", "STATUS", "DEPARTMENT", "EMAIL", "EXTERNAL_IDS"),
                "filter", Map.of("status", "ACTIVE"))).expect(200).body();
        assertThat(list.get("total").asInt()).isEqualTo(2);
        assertThat(list.get("rows").get(1).get(1).asString()).isEqualTo("2024-05-06");
        var grouped = c.post("/api/reports/run", Map.of("groupBy", List.of("DEPARTMENT", "STATUS"))).expect(200).body();
        assertThat(grouped.get("rows")).hasSize(3);
        c.post("/api/reports/run", Map.of("columns", List.of("CPF"))).expect(400);
        c.post("/api/reports/run", Map.of("groupBy", List.of("FULL_NAME"))).expect(422);
        c.post("/api/reports/run", Map.of("columns", List.of())).expect(422);

        var body = Map.of("columns", List.of("FULL_NAME", "HIRED_ON"));
        assertThat(c.download("/api/reports/export?format=CSV", body)).contains("\"'=1+1\";\"06/05/2024\"");
        assertThat(c.download("/api/reports/export?format=XLSX", body)).startsWith("PK");
        assertThat(c.get("/api/audit?action=REPORT_EXPORTED").toString()).contains("Nome completo").doesNotContain("Bia");
        newUser(c, Map.of("roleId", c.role("Consulta"))).post("/api/reports/export?format=CSV", body).expect(403);
    }

    @Test
    void paineisSaoPessoaisAteSeremCompartilhados() {
        var c = newCompany();
        var other = newUser(c, Map.of("roleId", c.role("Consulta")));
        var body = Map.of("name", "Meu painel", "shared", false, "definition", Map.of("widgets", List.of("people")));
        var id = id(c.post("/api/views?kind=DASHBOARD", body).expect(201).body());
        assertThat(other.get("/api/views?kind=DASHBOARD")).isEmpty();
        assertThat(c.get("/api/views?kind=REPORT")).isEmpty();
        c.call("PUT", "/api/views/" + id, Map.of("name", "Da empresa", "shared", true, "definition", Map.of("widgets", List.of()))).expect(204);
        assertThat(other.get("/api/views?kind=DASHBOARD").get(0).get("mine").asBoolean()).isFalse();
        other.call("PUT", "/api/views/" + id, body).expect(404);
        other.call("DELETE", "/api/views/" + id, null).expect(404);
        other.post("/api/views?kind=DASHBOARD", Map.of("name", "X", "shared", true, "definition", Map.of())).expect(403);
        assertThat(newCompany().get("/api/views?kind=DASHBOARD")).isEmpty();
        c.call("DELETE", "/api/views/" + id, null).expect(204);
    }
}
