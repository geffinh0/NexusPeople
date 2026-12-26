package com.nexuspeople;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Fechamento do mês, comparação entre fontes e consulta da auditoria. */
class MonthTest extends IntegrationTest {
    @Test
    void fechamentoGuardaORetratoDoMes() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        for (String name : List.of("Ana", "Beto", "Caio")) c.person(manual, Map.of("FULL_NAME", name, "HIRED_ON", "2024-01-10", "SALARY", "1000"));
        var now = YearMonth.now(ZoneId.of("America/Sao_Paulo"));
        c.post("/api/months", Map.of("month", now.minusMonths(3).toString())).expect(422);
        c.post("/api/months", Map.of("month", now.toString())).expect(204);
        c.person(manual, Map.of("FULL_NAME", "Dora", "HIRED_ON", "2024-01-10", "SALARY", "9000"));
        var month = c.get("/api/months").get(0);
        assertThat(month.get("headcount").asInt()).isEqualTo(3);
        assertThat(month.get("payroll").get("total").asInt()).isEqualTo(3000);
        assertThat(newUser(c, Map.of("roleId", c.role("Consulta"))).get("/api/months").get(0).get("payroll").isNull()).isTrue();
        newUser(c, Map.of("roleId", c.role("Consulta"))).call("POST", "/api/months", Map.of("month", now.toString())).expect(403);
        assertThat(newCompany().get("/api/months")).isEmpty();
    }

    @Test
    void comparacaoMostraQuemFaltaEOQueDiverge() {
        var c = newCompany();
        var folha = c.newSource("Folha");
        var ponto = c.newSource("Ponto");
        var ana = c.person(folha, Map.of("FULL_NAME", "Ana", "WORK_SCHEDULE", "44h", "SALARY", "1000"));
        c.person(folha, Map.of("FULL_NAME", "Beto"));
        c.person(ponto, Map.of("FULL_NAME", "Caio"));
        c.put("/api/people/" + ana + "/values", Map.of("sourceId", ponto, "values", Map.of("FULL_NAME", "ANA", "WORK_SCHEDULE", "40h", "SALARY", "2000"))).expect(200);
        var r = c.get("/api/sources/compare?a=" + folha + "&b=" + ponto);
        assertThat(r.get("both").asInt()).isEqualTo(1);
        assertThat(r.get("onlyA").get(0).get("fullName").asString()).isEqualTo("Beto");
        assertThat(r.get("onlyB").get(0).get("fullName").asString()).isEqualTo("Caio");
        assertThat(r.get("totalDifferences").asInt()).as("jornada e salário; o nome só muda em maiúsculas").isEqualTo(2);
        assertThat(r.toString()).contains("44h", "40h").doesNotContain("1000", "2000", "v1:");
    }

    @Test
    void auditoriaFiltraExportaERespeitaRestricao() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        var it = c.structure("DEPARTMENTS", "TI");
        var ana = c.person(manual, Map.of("FULL_NAME", "Ana", "DEPARTMENT", it));
        var beto = c.person(manual, Map.of("FULL_NAME", "Beto"));
        assertThat(c.get("/api/audit?entity=" + ana).toString()).contains("PERSON_CREATED").doesNotContain(beto.toString());
        assertThat(c.get("/api/audit?to=" + LocalDate.now().minusDays(3))).isEmpty();
        var auditor = newUser(c, Map.of("roleId", c.role("Auditor"), "departmentIds", List.of(it)));
        assertThat(auditor.get("/api/audit").toString()).contains(ana.toString()).doesNotContain(beto.toString(), "USER_INVITED");
        c.post("/api/reports/printed", Map.of("title", "Quadro")).expect(204);
        c.call("GET", "/api/audit", null).expect(200);
        assertThat(c.get("/api/audit").toString()).contains("REPORT_PRINTED");
    }
}
