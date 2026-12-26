package com.nexuspeople;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

class RecruitingTest extends IntegrationTest {
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Sao_Paulo"));

    private static UUID vacancy(Client c, String title, Map<String, ?> more) {
        var body = new HashMap<String, Object>(Map.of("title", title, "openings", 1, "status", "OPEN"));
        body.putAll(more);
        return id(c.post("/api/vacancies", body).expect(201).body());
    }

    private static UUID candidate(Client c, UUID vacancy, String name) {
        return id(c.post("/api/vacancies/" + vacancy + "/candidates", Map.of("name", name, "email", name.replace(' ', '.') + "@exemplo.test", "phone", "11 90000-0000", "origin", "Indicação")).expect(201).body());
    }

    private UUID resume(Client c, UUID candidate) throws Exception {
        UUID category = null;
        for (var x : c.get("/api/document-categories")) if (x.get("name").asString().equals("Currículo")) category = id(x);
        var response = mvc.perform(MockMvcRequestBuilders.multipart("/api/documents").file(new MockMultipartFile("file", "cv.pdf", null, "%PDF-1".getBytes()))
                .param("candidateId", candidate.toString()).param("categoryId", category.toString()).with(csrf()).cookie(c.session)).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(201);
        return id(json.readTree(response.getContentAsString()));
    }

    private int file(Client c, UUID id) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.get("/api/documents/" + id + "/file").cookie(c.session)).andReturn().getResponse().getStatus();
    }

    @Test
    void candidatoContratadoViraCadastroComOCurriculo() throws Exception {
        var c = newCompany();
        UUID it = c.structure("DEPARTMENTS", "TI");
        var vacancy = vacancy(c, "Analista", Map.of("departmentId", it, "openedOn", TODAY.minusDays(10)));
        var lia = candidate(c, vacancy, "Lia Dias");
        c.post("/api/vacancies/" + vacancy + "/candidates", Map.of("name", "Lia", "email", "LIA.dias@exemplo.test")).expect(409);
        var cv = resume(c, lia);
        c.post("/api/candidates/" + lia + "/stage", Map.of("stage", "INTERVIEW", "note", "Foi bem.")).expect(204);
        c.post("/api/candidates/" + lia + "/stage", Map.of("stage", "HIRED")).expect(422);

        UUID admission = null;
        for (var t : c.get("/api/process-templates")) if (t.get("name").asString().equals("Admissão")) admission = id(t);
        var hired = c.post("/api/candidates/" + lia + "/hire", Map.of("hiredOn", TODAY.plusDays(5), "templateId", admission)).expect(200).body();
        UUID person = UUID.fromString(hired.get("employeeId").asString());
        assertThat(c.get("/api/people/" + person).toString()).contains("Lia Dias", "TI");
        assertThat(c.get("/api/processes/" + hired.get("processId").asString()).get("process").get("employeeId").asString()).isEqualTo(person.toString());
        assertThat(id(c.get("/api/documents?employee=" + person).get("items").get(0))).isEqualTo(cv);
        assertThat(c.get("/api/vacancies/" + vacancy).get("vacancy").get("status").asString()).isEqualTo("FILLED");
        c.post("/api/candidates/" + lia + "/hire", Map.of("hiredOn", TODAY)).expect(409);
        c.post("/api/vacancies/" + vacancy + "/candidates", Map.of("name", "Tarde")).expect(409);
        var summary = c.get("/api/vacancies/summary");
        assertThat(summary.get("open").asInt()).isZero();
        assertThat(summary.get("averageDays").asDouble()).isEqualTo(10);
        assertThat(c.get("/api/audit").toString()).contains("CANDIDATE_HIRED").doesNotContain("Lia");

        // Homônimo: a contratação inteira espera a confirmação.
        var again = vacancy(c, "Outra", Map.of());
        var twin = candidate(c, again, "Lia Dias");
        c.post("/api/candidates/" + twin + "/hire", Map.of("hiredOn", TODAY)).expect(409);
        assertThat(c.get("/api/candidates/" + twin).get("candidate").get("stage").asString()).isEqualTo("NEW");
        c.post("/api/candidates/" + twin + "/hire", Map.of("hiredOn", TODAY, "sameName", true)).expect(200);

        c.call("DELETE", "/api/candidates/" + lia, null).expect(204);
        assertThat(file(c, cv)).as("o documento agora é da pessoa").isEqualTo(200);
    }

    @Test
    void quemParticipaVeSoASuaVagaEDaParecer() throws Exception {
        var c = newCompany();
        var boss = newUser(c, Map.of("roleId", c.role("Gestor"), "departmentIds", List.of(c.structure("DEPARTMENTS", "Vendas"))));
        UUID me = id(boss.get("/api/session").get("user"));
        var mine = vacancy(c, "Analista", Map.of("participants", List.of(me), "ownerId", id(c.get("/api/session").get("user"))));
        var other = vacancy(c, "Outra", Map.of());
        var lia = candidate(c, mine, "Lia Dias");
        var rui = candidate(c, other, "Rui Sá");
        var cv = resume(c, lia);
        c.post("/api/candidates/" + lia + "/comments", Map.of("body", "Pretensão combinada por telefone")).expect(204);
        assertThat(boss.get("/api/notifications").toString()).contains("Você participa da seleção para Analista").doesNotContain("Lia");

        assertThat(boss.get("/api/vacancies")).hasSize(1);
        boss.call("GET", "/api/vacancies/" + other, null).expect(404);
        boss.call("GET", "/api/candidates/" + rui, null).expect(404);
        assertThat(boss.get("/api/vacancies/" + mine).toString()).contains("Lia Dias").doesNotContain("exemplo.test", "90000-0000");
        assertThat(boss.get("/api/candidates/" + lia).toString()).doesNotContain("exemplo.test", "90000-0000", "Pretensão");
        assertThat(file(boss, cv)).isEqualTo(200);
        boss.call("DELETE", "/api/documents/" + cv, null).expect(403);
        boss.post("/api/candidates/" + lia + "/stage", Map.of("stage", "OFFER")).expect(403);
        boss.post("/api/candidates/" + lia + "/comments", Map.of("body", "x")).expect(403);
        boss.post("/api/candidates/" + lia + "/hire", Map.of("hiredOn", TODAY)).expect(403);
        boss.put("/api/vacancies/" + mine, Map.of("title", "X", "openings", 1, "status", "OPEN")).expect(403);
        boss.call("GET", "/api/vacancies/summary", null).expect(403);
        boss.post("/api/candidates/messages", Map.of("candidateIds", List.of(lia), "subject", "a", "body", "b")).expect(403);

        c.post("/api/candidates/" + lia + "/stage", Map.of("stage", "INTERVIEW")).expect(204);
        assertThat(boss.get("/api/notifications").toString()).contains("dê o seu parecer");
        boss.post("/api/candidates/" + lia + "/opinions", Map.of("verdict", "YES")).expect(422);
        boss.post("/api/candidates/" + lia + "/opinions", Map.of("verdict", "YES", "body", "Domina o assunto")).expect(204);
        boss.post("/api/candidates/" + rui + "/opinions", Map.of("verdict", "NO", "body", "x")).expect(404);
        assertThat(c.get("/api/candidates/" + lia).toString()).contains("Domina o assunto", "YES", "Pretensão");
        assertThat(c.get("/api/notifications").toString()).contains("deu parecer sobre um candidato");

        // Editar sem mexer em quem participa mantém a lista; tirar a pessoa fecha o acesso.
        c.put("/api/vacancies/" + mine, Map.of("title", "Analista", "openings", 1, "status", "OPEN")).expect(204);
        assertThat(boss.get("/api/vacancies")).hasSize(1);
        c.put("/api/vacancies/" + mine, Map.of("title", "Analista", "openings", 1, "status", "OPEN", "participants", List.of())).expect(204);
        boss.call("GET", "/api/candidates/" + lia, null).expect(404);
        assertThat(file(boss, cv)).isEqualTo(404);
        var reader = newUser(c, Map.of("roleId", c.role("Consulta")));
        c.put("/api/vacancies/" + mine, Map.of("title", "Analista", "openings", 1, "status", "OPEN", "participants", List.of(id(reader.get("/api/session").get("user"))))).expect(422);
        c.post("/api/candidates/messages", Map.of("candidateIds", List.of(lia), "subject", "a", "body", "b")).expect(409); // sem servidor de e-mail
    }

    @Test
    void recortePermissaoEExclusao() throws Exception {
        var c = newCompany();
        UUID it = c.structure("DEPARTMENTS", "TI"), sales = c.structure("DEPARTMENTS", "Vendas");
        var vacancy = vacancy(c, "Analista", Map.of("departmentId", it));
        var lia = candidate(c, vacancy, "Lia Dias");
        var cv = resume(c, lia);
        assertThat(newUser(c, Map.of("roleId", c.role("Gestor"))).get("/api/vacancies")).as("só vê a vaga em que foi incluído").isEmpty();
        newUser(c, Map.of("roleId", c.role("Consulta"))).call("GET", "/api/vacancies", null).expect(403);
        c.post("/api/roles", Map.of("name", "Seleção", "permissions", List.of("RECRUITING_MANAGE", "RECRUITING_DELETE"))).expect(201);
        var recruiter = newUser(c, Map.of("roleId", c.role("Seleção"), "departmentIds", List.of(it)));
        var other = newUser(c, Map.of("roleId", c.role("Seleção"), "departmentIds", List.of(sales)));
        assertThat(recruiter.get("/api/vacancies")).hasSize(1);
        assertThat(file(recruiter, cv)).isEqualTo(200);
        recruiter.post("/api/candidates/" + lia + "/hire", Map.of("hiredOn", TODAY)).expect(403);
        recruiter.post("/api/vacancies", Map.of("title", "Fora", "openings", 1, "status", "OPEN", "departmentId", sales)).expect(403);
        assertThat(other.get("/api/vacancies")).isEmpty();
        other.call("GET", "/api/vacancies/" + vacancy, null).expect(404);
        other.call("GET", "/api/candidates/" + lia, null).expect(404);
        other.call("DELETE", "/api/candidates/" + lia, null).expect(404);
        assertThat(file(other, cv)).isEqualTo(404);
        newCompany().call("GET", "/api/candidates/" + lia, null).expect(404);
        recruiter.call("DELETE", "/api/candidates/" + lia, null).expect(204);
        assertThat(file(recruiter, cv)).isEqualTo(404);
        assertThat(c.get("/api/vacancies/" + vacancy).get("candidates")).isEmpty();
    }
}
