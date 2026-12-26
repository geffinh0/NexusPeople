package com.nexuspeople;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SettingsTest extends IntegrationTest {
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Sao_Paulo"));

    private static Map<String, Object> settings(boolean calculate, int first, int total, boolean block) {
        return Map.of("calculateDeadlines", calculate, "trialFirstDays", first, "trialTotalDays", total, "blockSelfApproval", block, "retentionEmployeeYears", 5, "retentionCandidateMonths", 12);
    }

    private static UUID me(Client c) { return UUID.fromString(c.get("/api/session").get("user").get("id").asString()); }

    private static JsonNode due(Client c, String field) {
        for (var d : c.get("/api/people/due?days=400")) if (d.get("field").asString().equals(field)) return d;
        return null;
    }

    @Test
    void prazosSaemDaAdmissaoAteUmaFonteInformar() {
        var c = newCompany();
        UUID manual = c.source("Cadastro manual");
        var hired = TODAY.minusDays(10);
        var lia = c.person(manual, Map.of("FULL_NAME", "Lia Dias", "HIRED_ON", hired));
        c.person(manual, Map.of("FULL_NAME", "Antiga", "HIRED_ON", TODAY.minusYears(5)));
        var first = due(c, "TRIAL_FIRST_ENDS_ON");
        assertThat(first.get("date").asString()).isEqualTo(hired.plusDays(44).toString());
        assertThat(first.get("calculated").asBoolean()).isTrue();
        assertThat(due(c, "TRIAL_ENDS_ON").get("date").asString()).isEqualTo(hired.plusDays(89).toString());
        assertThat(c.field(lia, "VACATION_LIMIT").get("calculated").asString()).isEqualTo(hired.plusMonths(24).minusDays(30).toString());
        assertThat(c.field(lia, "VACATION_LIMIT").get("claims")).as("sugestão não vira declaração").isEmpty();

        c.put("/api/people/" + lia + "/values", Map.of("sourceId", manual, "values", Map.of("TRIAL_ENDS_ON", hired.plusDays(29)))).expect(200);
        assertThat(due(c, "TRIAL_FIRST_ENDS_ON")).isNull();
        assertThat(due(c, "TRIAL_ENDS_ON").get("calculated").asBoolean()).isFalse();

        c.put("/api/company/settings", settings(true, 60, 45, true)).expect(422);
        c.put("/api/company/settings", settings(true, 45, 120, true)).expect(422);
        c.put("/api/company/settings", settings(false, 45, 90, true)).expect(204);
        assertThat(due(c, "VACATION_LIMIT")).isNull();
        assertThat(c.get("/api/audit").toString()).contains("SETTINGS_CHANGED", "sim → não");
        newUser(c, Map.of("roleId", c.role("RH"))).put("/api/company/settings", settings(true, 45, 90, false)).expect(403);
    }

    @Test
    void prazoPulaOFeriadoDaUnidade() {
        var c = newCompany();
        UUID north = c.structure("UNITS", "Norte"), manual = c.source("Cadastro manual");
        var there = c.person(manual, Map.of("FULL_NAME", "Lia Dias", "UNIT", north));
        var elsewhere = c.person(manual, Map.of("FULL_NAME", "Rui Reis"));
        // Uma terça-feira útil, longe o bastante para o início ser antes dela.
        var day = TODAY.plusDays(7).with(TemporalAdjusters.next(DayOfWeek.TUESDAY));
        while (!db.sql("select business_day(cast(:d as date)) and business_day(cast(:d as date) + 1)").param("d", day).query(Boolean.class).single()) day = day.plusWeeks(1);
        c.post("/api/holidays", Map.of("day", day.minusYears(3), "name", "Aniversário da cidade", "unitId", north, "yearly", true)).expect(201);
        c.post("/api/holidays", Map.of("day", day.minusYears(3), "name", "De novo", "unitId", north, "yearly", true)).expect(409);
        int days = (int) (day.toEpochDay() - TODAY.toEpochDay());
        c.post("/api/process-templates", Map.of("name", "Prazo", "active", true, "steps", List.of(Map.of("title", "Fazer", "days", days, "approval", false)))).expect(201);
        UUID template = null;
        for (var t : c.get("/api/process-templates")) if (t.get("name").asString().equals("Prazo")) template = id(t);
        assertThat(dueOn(c, template, elsewhere)).isEqualTo(day.toString());
        assertThat(dueOn(c, template, there)).isEqualTo(day.plusDays(1).toString());

        var hr = newUser(c, Map.of("roleId", c.role("RH")));
        hr.call("DELETE", "/api/holidays/" + id(hr.get("/api/holidays").get(0)), null).expect(204);
        assertThat(newCompany().get("/api/holidays")).isEmpty();
    }

    private static String dueOn(Client c, UUID template, UUID person) {
        var process = id(c.post("/api/processes", Map.of("templateId", template, "employeeId", person)).expect(201).body());
        return c.get("/api/processes/" + process).get("steps").get(0).get("dueOn").asString();
    }

    @Test
    void quemPedeNaoAprovaOProprioPedido() {
        var c = newCompany();
        var other = newUser(c, Map.of("roleId", c.role("Gestor"), "name", "Outra pessoa"));
        var approval = new HashMap<String, Object>(Map.of("title", "Liberar compra", "approval", true, "assigneeId", me(c)));
        var task = id(c.post("/api/tasks", approval).expect(201).body());
        assertThat(c.get("/api/tasks/" + task).get("ownRequest").asBoolean()).isTrue();
        c.post("/api/tasks/" + task + "/decision", Map.of("approved", true)).expect(409);
        approval.put("assigneeId", me(other));
        c.put("/api/tasks/" + task, approval).expect(204);
        other.post("/api/tasks/" + task + "/decision", Map.of("approved", true)).expect(204);

        c.post("/api/process-templates", Map.of("name", "Meu", "active", true, "steps", List.of(Map.of("title", "Aprovar", "days", 0, "approval", true)))).expect(201);
        UUID template = null;
        for (var t : c.get("/api/process-templates")) if (t.get("name").asString().equals("Meu")) template = id(t);
        var process = id(c.post("/api/processes", Map.of("templateId", template)).expect(201).body());
        UUID step = id(c.get("/api/processes/" + process).get("steps").get(0));
        c.post("/api/tasks/" + step + "/decision", Map.of("approved", true)).expect(409);
        c.put("/api/company/settings", settings(true, 45, 90, false)).expect(204);
        c.post("/api/tasks/" + step + "/decision", Map.of("approved", true)).expect(204);
    }
}
