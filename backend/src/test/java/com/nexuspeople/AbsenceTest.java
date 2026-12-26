package com.nexuspeople;

import com.nexuspeople.datahub.ScheduledChangeRunner;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Férias por período, afastamentos, mudanças com data futura e histórico de salário. */
class AbsenceTest extends IntegrationTest {
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Sao_Paulo"));
    @Autowired ScheduledChangeRunner runner;

    private static JsonNode period(Client c, UUID person, int number) {
        for (var p : c.get("/api/people/" + person + "/absences").get("periods")) if (p.get("number").asInt() == number) return p;
        throw new AssertionError("sem período " + number);
    }

    private static String status(Client c, UUID person) { return c.get("/api/people/" + person).get("status").asString(); }

    /** Faz o dia marcado chegar. */
    private void arrive(Client c, UUID person) {
        UUID tenant = UUID.fromString(c.get("/api/session").get("tenantId").asString());
        tx.executeWithoutResult(t -> {
            scope.enter(null, tenant, false);
            db.sql("update scheduled_change set effective_on = brazil_today() where employee_id = :id").param("id", person).update();
            db.sql("update employee_leave set starts_on = brazil_today() where employee_id = :id and starts_on > brazil_today()").param("id", person).update();
        });
        runner.run();
    }

    @Test
    void feriasConsomemOPeriodoELimiteAcompanha() {
        var c = newCompany();
        var hired = TODAY.minusMonths(26);
        var lia = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Lia", "HIRED_ON", hired.toString()));
        var url = "/api/people/" + lia;
        assertThat(c.get(url + "/absences").get("periods")).hasSize(3);
        assertThat(period(c, lia, 1).get("limitOn").asString()).isEqualTo(hired.plusMonths(24).minusDays(30).toString());
        assertThat(c.field(lia, "VACATION_LIMIT").get("calculated").asString()).isEqualTo(hired.plusMonths(24).minusDays(30).toString());

        var past = hired.plusMonths(13);
        c.post(url + "/vacations", Map.of("number", 1, "startsOn", past.toString(), "days", 12)).expect(201);
        c.post(url + "/vacations", Map.of("number", 1, "startsOn", past.plusDays(5).toString(), "days", 5)).expect(409);
        c.post(url + "/vacations", Map.of("number", 1, "startsOn", past.plusDays(40).toString(), "days", 19)).expect(422);
        c.post(url + "/vacations", Map.of("number", 1, "startsOn", past.plusDays(40).toString(), "days", 8, "soldDays", 10)).expect(422); // nenhuma com 14 dias
        c.post(url + "/vacations", Map.of("number", 1, "startsOn", past.plusDays(40).toString(), "days", 18)).expect(201);
        assertThat(period(c, lia, 1).get("used").asInt()).isEqualTo(30);
        assertThat(period(c, lia, 1).get("limitOn").isNull()).isTrue();
        assertThat(c.field(lia, "VACATION_LIMIT").get("calculated").asString()).as("passa para o segundo período").isEqualTo(hired.plusMonths(36).minusDays(30).toString());

        // O terceiro período ainda não se completou.
        var future = TODAY.plusDays(20);
        c.post(url + "/vacations", Map.of("number", 3, "startsOn", future.toString(), "days", 10)).expect(422);
        c.post(url + "/vacations", Map.of("number", 3, "startsOn", future.toString(), "days", 10, "collective", true)).expect(201);
        assertThat(c.field(lia, "VACATION_STARTS_ON").get("claims").get(0).get("value").asString()).isEqualTo(future.toString());
        assertThat(c.get("/api/people/due").toString()).contains("VACATION_STARTS_ON");
        var away = c.get("/api/absences?from=" + TODAY + "&to=" + TODAY.plusDays(60));
        assertThat(away).hasSize(1);
        assertThat(away.get(0).get("returnsOn").asString()).isEqualTo(future.plusDays(10).toString());
        c.call("DELETE", url + "/vacations/" + id(c.get(url + "/absences").get("vacations").get(0)), null).expect(204);
        assertThat(c.field(lia, "VACATION_STARTS_ON").get("claims")).isEmpty();
    }

    @Test
    void periodosAntigosQuitadosEAfastamentosQueMudamAConta() {
        var c = newCompany();
        var hired = TODAY.minusYears(6).minusDays(10);
        var rui = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Rui", "HIRED_ON", hired.toString()));
        var url = "/api/people/" + rui;
        assertThat(c.field(rui, "VACATION_LIMIT").get("calculated").isNull()).as("não se sabe o que já tirou").isTrue();
        c.put(url + "/vacation-periods/5", Map.of("entitled", 30, "settled", true)).expect(204);
        assertThat(period(c, rui, 2).get("settled").asBoolean()).isTrue();
        assertThat(c.field(rui, "VACATION_LIMIT").get("calculated").asString()).isEqualTo(hired.plusYears(7).minusDays(30).toString());
        c.put(url + "/vacation-periods/6", Map.of("entitled", 18, "settled", false)).expect(204);
        assertThat(c.field(rui, "VACATION_LIMIT").get("calculated").asString()).isEqualTo(hired.plusYears(7).minusDays(18).toString());
        c.put(url + "/vacation-periods/5", Map.of("entitled", 30, "settled", false)).expect(204);
        assertThat(period(c, rui, 4).get("settled").asBoolean()).isTrue();
        assertThat(period(c, rui, 5).get("settled").asBoolean()).isFalse();

        // Licença sem remuneração estende o período; sete meses de doença fazem perdê-lo.
        var ana = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Ana", "HIRED_ON", TODAY.minusMonths(20).toString()));
        var start = TODAY.minusMonths(18);
        c.post("/api/people/" + ana + "/leaves", Map.of("kind", "UNPAID", "startsOn", start.toString(), "returnedOn", start.plusDays(40).toString())).expect(201);
        assertThat(period(c, ana, 1).get("endsOn").asString()).isEqualTo(TODAY.minusMonths(20).plusMonths(12).minusDays(1).plusDays(40).toString());
        var bia = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Bia", "HIRED_ON", TODAY.minusMonths(11).toString()));
        var back = TODAY.minusMonths(10).plusDays(200);
        c.post("/api/people/" + bia + "/leaves", Map.of("kind", "SICKNESS", "startsOn", TODAY.minusMonths(10).toString(), "returnedOn", back.toString())).expect(201);
        assertThat(period(c, bia, 1).get("lost").asBoolean()).isTrue();
        assertThat(period(c, bia, 2).get("startsOn").asString()).isEqualTo(back.toString());
    }

    @Test
    void afastamentoMudaASituacaoEOMotivoFicaReservado() {
        var c = newCompany();
        var lia = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Lia", "HIRED_ON", TODAY.minusYears(1).toString()));
        var url = "/api/people/" + lia;
        var leave = id(c.post(url + "/leaves", Map.of("kind", "SICKNESS", "startsOn", TODAY.minusDays(3).toString(), "expectedReturn", TODAY.plusDays(12).toString())).expect(201).body());
        assertThat(status(c, lia)).isEqualTo("ON_LEAVE");
        assertThat(c.get("/api/people/due").toString()).contains("LEAVE_ENDS_ON");
        assertThat(c.get(url + "/absences").toString()).doesNotContain("Doença", "SICKNESS");
        assertThat(c.post(url + "/leaves/sensitive", null).expect(200).body().get(leave.toString()).asString()).isEqualTo("Doença");
        var boss = newUser(c, Map.of("roleId", c.role("Gestor")));
        boss.post(url + "/leaves/sensitive", null).expect(403);
        boss.post(url + "/leaves", Map.of("kind", "OTHER", "startsOn", TODAY.toString())).expect(403);
        assertThat(c.get("/api/audit").toString()).contains("LEAVE_ADDED").doesNotContain("SICKNESS", "Doença");
        c.post(url + "/vacations", Map.of("number", 1, "startsOn", TODAY.plusDays(5).toString(), "days", 30)).expect(409);

        c.post(url + "/leaves/" + leave + "/return", Map.of("day", TODAY.plusDays(20).toString(), "expected", true)).expect(200);
        assertThat(c.field(lia, "LEAVE_ENDS_ON").get("claims").get(0).get("value").asString()).isEqualTo(TODAY.plusDays(20).toString());
        c.post(url + "/leaves/" + leave + "/return", Map.of("day", TODAY.toString(), "expected", false)).expect(200);
        assertThat(status(c, lia)).isEqualTo("ACTIVE");
        assertThat(c.field(lia, "LEAVE_ENDS_ON").get("claims")).isEmpty();

        // Marcado para a frente: a situação só muda no dia.
        c.post(url + "/leaves", Map.of("kind", "MATERNITY", "startsOn", TODAY.plusDays(30).toString(), "expectedReturn", TODAY.plusDays(150).toString())).expect(201);
        assertThat(status(c, lia)).isEqualTo("ACTIVE");
        arrive(c, lia);
        assertThat(status(c, lia)).isEqualTo("ON_LEAVE");
        // Quem tira o afastamento de cena devolve a pessoa ao quadro.
        c.call("DELETE", url + "/leaves/" + id(c.get(url + "/absences").get("leaves").get(0)), null).expect(204);
        assertThat(status(c, lia)).isEqualTo("ACTIVE");
    }

    @Test
    void mudancaMarcadaValeNoDiaComOAcessoDeQuemMarcou() {
        var c = newCompany();
        UUID manual = c.source("Cadastro manual"), it = c.structure("DEPARTMENTS", "TI"), sales = c.structure("DEPARTMENTS", "Vendas");
        var lia = c.person(manual, Map.of("FULL_NAME", "Lia", "HIRED_ON", TODAY.minusYears(1).toString(), "DEPARTMENT", it.toString(), "SALARY", "3000"));
        var url = "/api/people/" + lia;
        var change = Map.of("sourceId", manual, "values", Map.of("DEPARTMENT", sales.toString(), "SALARY", "3600"), "effectiveOn", TODAY.plusDays(10).toString(), "reason", "Promoção");
        assertThat(c.put(url + "/values", change).expect(200).body().get("scheduled").asBoolean()).isTrue();
        c.put(url + "/values", Map.of("sourceId", manual, "values", Map.of("FULL_NAME", "Outra"), "effectiveOn", TODAY.plusDays(10).toString())).expect(422);
        var person = c.get(url);
        assertThat(person.get("scheduled")).hasSize(1);
        assertThat(person.get("scheduled").toString()).contains("Vendas", "Promoção").doesNotContain("3600");
        assertThat(c.field(lia, "DEPARTMENT").get("claims").get(0).get("display").asString()).isEqualTo("TI");
        runner.run();
        assertThat(c.field(lia, "DEPARTMENT").get("claims").get(0).get("display").asString()).as("ainda não chegou o dia").isEqualTo("TI");
        arrive(c, lia);
        assertThat(c.field(lia, "DEPARTMENT").get("claims").get(0).get("display").asString()).isEqualTo("Vendas");
        assertThat(c.get(url).get("scheduled")).isEmpty();
        var pay = c.post(url + "/compensation/sensitive", null).expect(200).body();
        assertThat(pay).hasSize(2);
        assertThat(pay.get(0).get("display").asString()).isEqualTo("3600.00");
        assertThat(pay.get(0).get("reason").asString()).isEqualTo("Promoção");
        assertThat(c.get("/api/audit").toString()).contains("CHANGE_SCHEDULED").doesNotContain("3600");

        // Retirada antes do dia não acontece; de quem perdeu o acesso, falha e avisa.
        c.put(url + "/values", change).expect(200);
        c.call("DELETE", url + "/scheduled/" + id(c.get(url).get("scheduled").get(0)), null).expect(204);
        var hr = newUser(c, Map.of("roleId", c.role("RH")));
        hr.put(url + "/values", Map.of("sourceId", manual, "values", Map.of("DEPARTMENT", it.toString()), "effectiveOn", TODAY.plusDays(3).toString())).expect(200);
        UUID tenant = UUID.fromString(c.get("/api/session").get("tenantId").asString()), user = id(hr.get("/api/session").get("user"));
        tx.executeWithoutResult(t -> { scope.enter(null, tenant, false); db.sql("update membership set status = 'DISABLED' where user_id = :id").param("id", user).update(); });
        arrive(c, lia);
        assertThat(c.get(url).get("scheduled").get(0).get("status").asString()).isEqualTo("FAILED");
        assertThat(c.get("/api/notifications").toString()).contains("não pôde ser aplicada");
        assertThat(c.field(lia, "DEPARTMENT").get("claims").get(0).get("display").asString()).isEqualTo("Vendas");
    }

    @Test
    void listaDePresencaPorTurnoETrocaDeFonteOficialDizOEfeito() {
        var c = newCompany();
        UUID manual = c.source("Cadastro manual"), other = c.newSource("Ponto"), it = c.structure("DEPARTMENTS", "TI");
        var ana = c.person(manual, Map.of("FULL_NAME", "Ana", "HIRED_ON", TODAY.minusYears(2).toString(), "WORK_SCHEDULE", "Turno A", "DEPARTMENT", it.toString()));
        var bia = c.person(manual, Map.of("FULL_NAME", "Bia", "HIRED_ON", TODAY.minusYears(2).toString(), "WORK_SCHEDULE", "turno a"));
        c.person(manual, Map.of("FULL_NAME", "Caio", "HIRED_ON", TODAY.minusYears(2).toString(), "WORK_SCHEDULE", "Turno B"));
        c.person(manual, Map.of("FULL_NAME", "Duda", "HIRED_ON", TODAY.plusDays(5).toString(), "WORK_SCHEDULE", "Turno A"));
        c.post("/api/people/" + ana + "/vacations", Map.of("startsOn", TODAY.toString(), "days", 10, "collective", true)).expect(201);
        c.post("/api/people/" + bia + "/external-ids", Map.of("sourceId", other, "externalId", "B77")).expect(204);
        assertThat(c.get("/api/people/schedules")).hasSize(2);
        var today = c.get("/api/people/attendance?day=" + TODAY + "&schedule=Turno A");
        assertThat(today).hasSize(2);
        assertThat(today.get(0).get("away").asString()).isEqualTo("Férias");
        assertThat(today.get(1).get("registration").asString()).isEqualTo("B77");
        assertThat(today.get(1).get("away").isNull()).isTrue();
        assertThat(c.get("/api/people/attendance?day=" + TODAY.plusDays(5) + "&schedule=Turno A")).hasSize(3);
        assertThat(c.get("/api/people?schedule=Turno A").get("total").asInt()).isEqualTo(3);
        assertThat(newUser(c, Map.of("roleId", c.role("Gestor"), "departmentIds", java.util.List.of(it))).get("/api/people/attendance?day=" + TODAY)).hasSize(1);

        c.put("/api/people/" + bia + "/values", Map.of("sourceId", other, "values", Map.of("WORK_SCHEDULE", "Turno C"))).expect(200);
        assertThat(c.get("/api/people?conflicts=true").get("items").get(0).get("differs").asString()).isEqualTo("Jornada");
        assertThat(c.get("/api/authorities/WORK_SCHEDULE/effect?source=" + other).get("people").asInt()).isEqualTo(1);
    }

    @Test
    void quemVoltaPrecisaDeNovoContrato() {
        var c = newCompany();
        UUID manual = c.source("Cadastro manual"), contract = null;
        for (var x : c.get("/api/document-categories")) if (x.get("name").asString().equals("Contrato de trabalho")) { contract = id(x); assertThat(x.get("perLink").asBoolean()).isTrue(); }
        c.put("/api/document-categories/" + contract, Map.of("name", "Contrato de trabalho", "restricted", false, "required", true, "active", true)).expect(204);
        var lia = c.person(manual, Map.of("FULL_NAME", "Lia", "HIRED_ON", TODAY.minusYears(3).toString(), "STATUS", "TERMINATED", "TERMINATED_ON", TODAY.minusDays(20).toString()));
        UUID tenant = UUID.fromString(c.get("/api/session").get("tenantId").asString()), category = contract;
        tx.executeWithoutResult(t -> {
            scope.enter(null, tenant, false);
            db.sql("insert into document (tenant_id, category_id, employee_id, external_url, created_by, created_at) select ctx_tenant(), :category, :id, 'https://exemplo.test/c', user_id, now() - interval '2 years' from membership limit 1").param("category", category).param("id", lia).update();
        });
        c.put("/api/people/" + lia + "/values", Map.of("sourceId", manual, "values", Map.of("STATUS", "ACTIVE", "HIRED_ON", TODAY.minusDays(1).toString()))).expect(200);
        assertThat(c.get("/api/documents/missing").get("total").asInt()).isEqualTo(1);
        assertThat(c.get("/api/people/" + lia + "/absences").get("periods")).as("a contagem de férias recomeça").hasSize(1);
    }
}
