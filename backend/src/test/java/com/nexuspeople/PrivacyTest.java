package com.nexuspeople;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

class PrivacyTest extends IntegrationTest {
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Sao_Paulo"));

    private static Map<String, Object> left(String name, LocalDate day) {
        return Map.of("FULL_NAME", name, "HIRED_ON", day.minusYears(1), "TERMINATED_ON", day, "STATUS", "TERMINATED");
    }

    @Test
    void anonimizaSoDepoisDoPrazoEMantemOsNumeros() throws Exception {
        var c = newCompany();
        UUID it = c.structure("DEPARTMENTS", "TI"), manual = c.source("Cadastro manual");
        var values = new java.util.HashMap<>(left("Lia Dias", TODAY.minusYears(6)));
        values.putAll(Map.of("CPF", "529.982.247-25", "PHONE", "11 91234-5678", "DEPARTMENT", it, "TERMINATION_REASON", "Pedido de demissão"));
        var lia = c.person(manual, values);
        c.post("/api/people/" + lia + "/external-ids", Map.of("sourceId", manual, "externalId", "MAT-778")).expect(204);
        var rui = c.person(manual, left("Rui Reis", TODAY.minusYears(6)));
        c.person(manual, left("Recente", TODAY.minusYears(2)));
        c.person(manual, Map.of("FULL_NAME", "Ativa", "HIRED_ON", TODAY.minusYears(9)));
        // Citada em texto livre de outra coisa, com e sem acento, e um nome parecido que não pode sumir.
        var loose = id(c.post("/api/tasks", Map.of("title", "Cobrar LÍA  DIAS", "description", "CPF 529.982.247-25, tel. (11) 91234-5678. Falar com Lia Diasporá")).expect(201).body());
        var task = id(c.post("/api/tasks", Map.of("title", "Conferir", "description", "Ligar para Lia", "employeeId", lia)).expect(201).body());

        // Um exame ocupacional é guardado por 20 anos e segura o cadastro inteiro.
        UUID exam = null;
        for (var x : c.get("/api/document-categories")) if (x.get("name").asString().startsWith("Exame")) exam = id(x);
        mvc.perform(MockMvcRequestBuilders.multipart("/api/documents").file(new MockMultipartFile("file", "aso.pdf", null, "%PDF-1".getBytes()))
                .param("employeeId", rui.toString()).param("categoryId", exam.toString()).with(csrf()).cookie(c.session)).andReturn();

        var due = c.get("/api/privacy/retention");
        assertThat(due.get("totalPeople").asInt()).isEqualTo(1);
        assertThat(id(due.get("people").get(0))).isEqualTo(lia);
        c.post("/api/privacy/people/anonymize", Map.of("ids", List.of(lia, rui))).expect(409);
        assertThat(c.get("/api/people/" + lia).get("fullName").asString()).as("tudo ou nada").isEqualTo("Lia Dias");
        alone(c);
        c.post("/api/privacy/people/anonymize", Map.of("ids", List.of(lia))).expect(200);

        var after = c.get("/api/people/" + lia);
        assertThat(after.toString()).contains("Pessoa anonimizada", "TI").doesNotContain("Lia", "MAT-778", "91234", "Pedido de");
        assertThat(after.get("anonymizedAt").isNull()).isFalse();
        assertThat(c.get("/api/people/" + lia + "/history").toString()).doesNotContain("Lia");
        assertThat(c.get("/api/tasks/" + task).toString()).doesNotContain("Lia");
        assertThat(c.get("/api/tasks/" + loose).toString()).contains("Cobrar •••", "Lia Diasporá").doesNotContain("529", "91234", "LÍA");
        assertThat(c.get("/api/audit").toString()).contains("PERSON_ANONYMIZED").doesNotContain("MAT-778", "Lia D");
        assertThat(c.get("/api/people?q=Lia").get("total").asInt()).isZero();
        c.put("/api/people/" + lia + "/values", Map.of("sourceId", manual, "values", Map.of("PHONE", "1"))).expect(409);
        c.post("/api/people/" + lia + "/external-ids", Map.of("sourceId", manual, "externalId", "MAT-778")).expect(409);
        c.post("/api/privacy/people/anonymize", Map.of("ids", List.of(lia))).expect(409);
        // O CPF ficou livre: a pessoa pode voltar como um cadastro novo.
        c.person(manual, Map.of("FULL_NAME", "Lia Dias", "CPF", "529.982.247-25"));
    }

    /** Empresa em que uma pessoa só pode eliminar. */
    private static void alone(Client c) {
        c.put("/api/company/settings", Map.of("calculateDeadlines", true, "trialFirstDays", 45, "trialTotalDays", 90, "blockSelfApproval", true, "retentionEmployeeYears", 5, "retentionCandidateMonths", 12, "confirmErasure", false)).expect(204);
    }

    @Test
    void eliminarPedeUmaSegundaPessoaEOAuditorSoAcompanha() {
        var c = newCompany();
        UUID manual = c.source("Cadastro manual"), lia = c.person(manual, left("Lia Dias", TODAY.minusYears(6)));
        var ids = Map.of("ids", List.of(lia));
        c.post("/api/privacy/people/anonymize", ids).expect(409); // não há quem confirme
        var dpo = newUser(c, Map.of("roleId", c.role("Encarregado de dados"), "name", "Dora"));
        var auditor = newUser(c, Map.of("roleId", c.role("Auditor"), "name", "Alex"));
        assertThat(c.post("/api/privacy/people/anonymize", ids).expect(200).body().get("waiting").asBoolean()).isTrue();
        c.post("/api/privacy/people/anonymize", ids).expect(409); // já espera
        assertThat(c.get("/api/people/" + lia).get("fullName").asString()).isEqualTo("Lia Dias");
        assertThat(dpo.get("/api/notifications").toString()).contains("falta outra pessoa confirmar").doesNotContain("Lia");
        assertThat(dpo.get("/api/privacy/retention").get("people").get(0).get("waiting").asBoolean()).isTrue();

        var open = auditor.get("/api/privacy/erasures").get(0);
        assertThat(open.get("names").toString()).contains("Lia Dias");
        String path = "/api/privacy/erasures/" + id(open);
        auditor.post(path, Map.of("approved", true)).expect(403);
        auditor.post("/api/privacy/people/anonymize", ids).expect(403);
        auditor.get("/api/privacy/requests");
        c.post(path, Map.of("approved", true)).expect(409);
        newCompany().post(path, Map.of("approved", false)).expect(404);
        dpo.post(path, Map.of("approved", false)).expect(422);
        dpo.post(path, Map.of("approved", false, "note", "Falta o aval do jurídico")).expect(204);
        c.post("/api/privacy/people/anonymize", ids).expect(200);
        path = "/api/privacy/erasures/" + id(c.get("/api/privacy/erasures").get(0));
        dpo.post(path, Map.of("approved", true)).expect(204);
        dpo.post(path, Map.of("approved", true)).expect(404);
        assertThat(c.get("/api/people/" + lia).get("fullName").asString()).isEqualTo("Pessoa anonimizada");
        assertThat(c.get("/api/privacy/erasures").toString()).contains("Dora", "aval").doesNotContain("Lia");
    }

    @Test
    void outraEmpresaNaoAnonimizaNemPelaFuncaoDoBanco() {
        var c = newCompany();
        var lia = c.person(c.source("Cadastro manual"), left("Lia Dias", TODAY.minusYears(6)));
        var other = newCompany();
        other.post("/api/privacy/people/anonymize", Map.of("ids", List.of(lia))).expect(409);
        other.post("/api/privacy/people/" + lia + "/export", null).expect(404);
        UUID tenant = UUID.fromString(other.get("/api/session").get("tenantId").asString());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tx.executeWithoutResult(t -> {
            scope.enter(null, tenant, false);
            db.sql("select anonymize_employees(array[:id], null)").param("id", lia).query().listOfRows();
        })).hasStackTraceContaining("prazo de guarda");
        assertThat(c.get("/api/people/" + lia).get("fullName").asString()).isEqualTo("Lia Dias");
    }

    @Test
    void candidatoNaoContratadoSaiDepoisDoPrazo() {
        var c = newCompany();
        var vacancy = id(c.post("/api/vacancies", Map.of("title", "Analista", "openings", 1, "status", "OPEN")).expect(201).body());
        var old = id(c.post("/api/vacancies/" + vacancy + "/candidates", Map.of("name", "Lia")).expect(201).body());
        var recent = id(c.post("/api/vacancies/" + vacancy + "/candidates", Map.of("name", "Rui")).expect(201).body());
        for (var id : List.of(old, recent)) c.post("/api/candidates/" + id + "/stage", Map.of("stage", "REJECTED")).expect(204);
        UUID tenant = UUID.fromString(c.get("/api/session").get("tenantId").asString());
        tx.executeWithoutResult(t -> {
            scope.enter(null, tenant, false);
            db.sql("update candidate set stage_at = now() - interval '13 months' where id = :id").param("id", old).update();
        });
        assertThat(c.get("/api/privacy/retention").get("totalCandidates").asInt()).isEqualTo(1);
        c.post("/api/privacy/candidates/delete", Map.of("ids", List.of(old, recent))).expect(409);
        alone(c);
        c.post("/api/privacy/candidates/delete", Map.of("ids", List.of(old))).expect(200);
        assertThat(c.get("/api/vacancies/" + vacancy).get("candidates")).hasSize(1);
    }

    @Test
    void pedidoDoTitularTemPrazoEExportacaoFicaRegistrada() {
        var c = newCompany();
        var lia = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Lia Dias", "CPF", "529.982.247-25"));
        c.post("/api/privacy/requests", Map.of("kind", "ACCESS", "status", "OPEN")).expect(422);
        var body = new java.util.HashMap<String, Object>(Map.of("kind", "ACCESS", "status", "OPEN", "employeeId", lia, "receivedOn", TODAY.minusDays(3)));
        var request = id(c.post("/api/privacy/requests", body).expect(201).body());
        assertThat(c.get("/api/privacy/requests").get(0).get("dueOn").asString()).isEqualTo(TODAY.plusDays(12).toString());
        body.put("status", "DONE");
        c.put("/api/privacy/requests/" + request, body).expect(422);
        body.put("answer", "Enviado por carta.");
        c.put("/api/privacy/requests/" + request, body).expect(204);
        newCompany().put("/api/privacy/requests/" + request, Map.of("kind", "ACCESS", "status", "OPEN", "requester", "x")).expect(404);

        assertThat(c.post("/api/privacy/people/" + lia + "/export", null).expect(200).body().toString()).contains("Lia Dias", "52998224725");
        assertThat(c.get("/api/audit").toString()).contains("PERSON_EXPORTED").doesNotContain("52998224725", "Lia");

        UUID it = c.structure("DEPARTMENTS", "TI");
        newUser(c, Map.of("roleId", c.role("RH"))).call("GET", "/api/privacy/requests", null).expect(403);
        newUser(c, Map.of("roleId", c.role("Administrador da empresa"), "departmentIds", List.of(it))).call("GET", "/api/privacy/retention", null).expect(403);
        c.post("/api/roles", Map.of("name", "Encarregado", "permissions", List.of("PRIVACY_VIEW", "PRIVACY_MANAGE", "PEOPLE_VIEW"))).expect(201);
        newUser(c, Map.of("roleId", c.role("Encarregado"))).post("/api/privacy/people/" + lia + "/export", null).expect(403);
    }
}
