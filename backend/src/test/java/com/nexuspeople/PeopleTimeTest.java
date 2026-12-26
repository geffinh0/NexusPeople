package com.nexuspeople;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Situação pelas datas, lotação de cada época, busca e cadastros repetidos. */
class PeopleTimeTest extends IntegrationTest {
    private static int total(Client c, String query) { return c.get("/api/people?" + query).get("total").asInt(); }

    @Test
    void situacaoSegueAsDatas() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        String past = LocalDate.now().minusDays(40).toString(), future = LocalDate.now().plusDays(20).toString();
        c.person(manual, Map.of("FULL_NAME", "Vai Entrar", "HIRED_ON", future));
        c.person(manual, Map.of("FULL_NAME", "Vai Sair", "HIRED_ON", past, "TERMINATED_ON", future, "STATUS", "TERMINATED"));
        c.person(manual, Map.of("FULL_NAME", "Já Saiu", "HIRED_ON", past, "TERMINATED_ON", LocalDate.now().minusDays(3).toString()));
        c.person(manual, Map.of("FULL_NAME", "Afastada", "HIRED_ON", past, "STATUS", "ON_LEAVE"));
        c.person(manual, Map.of("FULL_NAME", "Desistiu", "HIRED_ON", past, "STATUS", "WITHDRAWN"));
        var o = c.get("/api/overview");
        assertThat(List.of(o.get("active").asInt(), o.get("onLeave").asInt(), o.get("terminated").asInt(), o.get("upcoming").asInt())).containsExactly(1, 1, 1, 1);
        assertThat(total(c, "status=UPCOMING")).isEqualTo(1);
        assertThat(total(c, "status=PRESENT")).isEqualTo(2).isEqualTo(total(c, "onDate=" + LocalDate.now()));
        String month = LocalDate.now().toString().substring(0, 7);
        assertThat(c.get("/api/analytics?from=" + month + "&to=" + month).get("total").get("closing").asInt()).isEqualTo(2);
        c.post("/api/people", Map.of("sourceId", manual, "values", Map.of("FULL_NAME", "X", "HIRED_ON", "2024-02-01", "TERMINATED_ON", "2024-01-01"))).expect(422);
    }

    @Test
    void transferenciaNaoMudaOPassado() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        var it = c.structure("DEPARTMENTS", "TI");
        var hr = c.structure("DEPARTMENTS", "RH");
        var ana = c.person(manual, Map.of("FULL_NAME", "Ana", "HIRED_ON", "2024-01-10", "DEPARTMENT", it));
        c.put("/api/people/" + ana + "/values", Map.of("sourceId", manual, "values", Map.of("DEPARTMENT", hr), "effectiveOn", "2025-03-01")).expect(200);
        assertThat(total(c, "onDate=2025-02-15&department=" + it)).isEqualTo(1);
        assertThat(total(c, "onDate=2025-02-15&department=" + hr)).isZero();
        assertThat(total(c, "onDate=2025-03-15&department=" + hr)).isEqualTo(1);
        assertThat(total(c, "department=" + hr)).isEqualTo(1);
        assertThat(total(c, "hiredFrom=2024-01-01&hiredTo=2024-01-31&department=" + it)).isEqualTo(1);
        var months = c.get("/api/analytics?from=2025-02&to=2025-03&department=" + it).get("months");
        assertThat(months.get(0).get("closing").asInt()).isEqualTo(1);
        assertThat(months.get(1).get("closing").asInt()).isZero();
        assertThat(c.get("/api/people/" + ana).get("placements")).hasSize(2);
        // Corrigir no dia do cadastro não é transferência.
        var beto = c.person(manual, Map.of("FULL_NAME", "Beto", "HIRED_ON", "2024-01-10", "DEPARTMENT", it));
        c.put("/api/people/" + beto + "/values", Map.of("sourceId", manual, "values", Map.of("DEPARTMENT", hr))).expect(200);
        assertThat(c.get("/api/people/" + beto).get("placements")).hasSize(1);
    }

    @Test
    void buscaIgnoraAcentoEOrdemEAchaPorCpfEEmail() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        c.person(manual, Map.of("FULL_NAME", "José Antônio da Conceição", "CPF", "529.982.247-25", "EMAIL", "ze@empresa.test"));
        assertThat(total(c, "q=conceicao jose")).isEqualTo(1);
        assertThat(total(c, "q=ze@empresa.test")).isEqualTo(1);
        assertThat(total(c, "q=52998224725")).isEqualTo(1);
        assertThat(total(newUser(c, Map.of("roleId", c.role("Consulta"))), "q=52998224725")).as("sem permissão, o CPF não confirma ninguém").isZero();
        assertThat(total(c, "q=maria jose")).isZero();
        c.person(manual, Map.of("FULL_NAME", "Ana Lima Costa"));
        c.person(manual, Map.of("FULL_NAME", "Mariana Lima"));
        c.person(manual, Map.of("FULL_NAME", "Ana Lima"));
        assertThat(c.get("/api/people?q=ana lima").get("items").toString()).as("o nome exato vem primeiro, mesmo que a ordem alfabética diga outra coisa")
                .containsSubsequence("\"Ana Lima\"", "Ana Lima Costa", "Mariana Lima");
    }

    @Test
    void mesmoNomePedeConfirmacaoECadastrosRepetidosSeJuntam() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        var folha = c.newSource("Folha");
        var keep = c.person(manual, Map.of("FULL_NAME", "Ana Reis", "HIRED_ON", "2024-01-10"));
        c.post("/api/people", Map.of("sourceId", folha, "values", Map.of("FULL_NAME", "ANA REIS"))).expect(409);
        var gone = id(c.post("/api/people", Map.of("sourceId", folha, "externalId", "77", "sameName", true,
                "values", Map.of("FULL_NAME", "ANA REIS", "CPF", "529.982.247-25", "SALARY", "3000"))).expect(201).body());
        var task = id(c.post("/api/tasks", Map.of("title", "Conferir", "employeeId", gone)).expect(201).body());
        c.post("/api/people/" + keep + "/merge", Map.of("otherId", gone)).expect(204);
        c.call("GET", "/api/people/" + gone, null).expect(404);
        assertThat(total(c, "q=77")).isEqualTo(1);
        assertThat(c.post("/api/people/" + keep + "/sensitive", null).expect(200).body().toString()).contains("52998224725", "3000.00");
        assertThat(c.get("/api/tasks/" + task).toString()).contains(keep.toString());
        assertThat(c.get("/api/people/" + keep).get("status").asString()).isEqualTo("ACTIVE");
    }

    @Test
    void vencimentosEOQueFaltaNoCadastro() {
        var c = newCompany();
        var manual = c.source("Cadastro manual");
        c.person(manual, Map.of("FULL_NAME", "Ana", "HIRED_ON", "2024-01-10", "MEDICAL_EXAM_DUE", LocalDate.now().minusDays(5).toString(),
                "VACATION_LIMIT", LocalDate.now().plusDays(300).toString()));
        assertThat(c.get("/api/people/due?days=30")).hasSize(1);
        assertThat(c.get("/api/people/due?days=365")).hasSize(2);
        assertThat(c.get("/api/people?incomplete=true").get("items").get(0).get("missing").asString()).contains("departamento", "CPF");
        assertThat(newUser(c, Map.of("roleId", c.role("Consulta"))).get("/api/people?incomplete=true").get("items").get(0).get("missing").asString()).doesNotContain("CPF");
    }
}
