package com.nexuspeople;

import com.nexuspeople.automation.AutomationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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

class DocumentTest extends IntegrationTest {
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Sao_Paulo"));
    private static final byte[] PDF = "%PDF-1.4 conteúdo reservado".getBytes(StandardCharsets.UTF_8);
    @Autowired AutomationService automations;

    private Response send(Client c, String path, String name, byte[] content, Map<String, ?> fields) {
        try {
            var request = MockMvcRequestBuilders.multipart(path);
            if (content != null) request.file(new MockMultipartFile("file", name, "text/html", content));
            fields.forEach((k, v) -> request.param(k, v.toString()));
            var response = mvc.perform(request.with(csrf()).cookie(c.session)).andReturn().getResponse();
            String text = response.getContentAsString(StandardCharsets.UTF_8);
            return new Response(response.getStatus(), text.isBlank() ? null : json.readTree(text), null);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private org.springframework.mock.web.MockHttpServletResponse file(Client c, UUID id) {
        try {
            return mvc.perform(MockMvcRequestBuilders.get("/api/documents/" + id + "/file").cookie(c.session)).andReturn().getResponse();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static UUID category(Client c, String name) {
        for (var x : c.get("/api/document-categories")) if (x.get("name").asString().equals(name)) return id(x);
        throw new AssertionError(name);
    }

    private static void category(Client c, String name, boolean restricted, boolean required) {
        c.put("/api/document-categories/" + category(c, name), Map.of("name", name, "restricted", restricted, "required", required, "active", true)).expect(204);
    }

    private Client member(Client c, String role, Map<String, Object> more) {
        var access = new HashMap<String, Object>(more);
        access.put("roleId", c.role(role));
        access.put("name", role + " " + UUID.randomUUID());
        return newUser(c, access);
    }

    private static UUID me(Client c) { return UUID.fromString(c.get("/api/session").get("user").get("id").asString()); }

    @Test
    void documentoFicaCifradoVersionadoEAuditado() throws Exception {
        var c = newCompany();
        var person = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Lia Dias"));
        var fields = Map.of("employeeId", person, "categoryId", category(c, "Contrato de trabalho"), "title", "Contrato de Lia");
        send(c, "/api/documents", "pagina.pdf", "<html>".getBytes(), fields).expect(422);
        send(c, "/api/documents", "a.docx", "PK\3\4 [Content_Types].xml word/ vbaProject.bin".getBytes(), fields).expect(422);
        send(c, "/api/documents", null, null, fields).expect(422);
        var link = new HashMap<String, Object>(fields);
        link.put("externalUrl", "javascript:alert(1)");
        send(c, "/api/documents", null, null, link).expect(422);
        link.put("externalUrl", "https://arquivos.exemplo/contrato/1");
        send(c, "/api/documents", null, null, link).expect(201);

        var id = id(send(c, "/api/documents", "..\\..\\contrato\r\n assinado.exe", PDF, fields).expect(201).body());
        var response = file(c, id);
        assertThat(response.getContentAsByteArray()).isEqualTo(PDF);
        assertThat(response.getContentType()).isEqualTo("application/octet-stream");
        assertThat(response.getHeader("Content-Disposition")).startsWith("attachment").contains("contrato%20assinado.pdf");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        send(c, "/api/documents/" + id + "/versions", "contrato 2.pdf", "%PDF-2 novo".getBytes(), Map.of()).expect(204);
        assertThat(file(c, id).getContentAsString()).isEqualTo("%PDF-2 novo");
        assertThat(c.get("/api/documents/" + id + "/versions")).hasSize(2);
        assertThat(c.get("/api/documents?employee=" + person).get("total").asInt()).isEqualTo(2);

        UUID tenant = UUID.fromString(c.get("/api/session").get("tenantId").asString());
        tx.executeWithoutResult(t -> {
            scope.enter(null, tenant, false);
            for (var content : db.sql("select content from document_version").query(byte[].class).list())
                assertThat(new String(content, StandardCharsets.ISO_8859_1)).doesNotContain("PDF", "reservado");
        });
        String log = c.get("/api/audit").toString();
        assertThat(log).contains("DOCUMENT_ADDED", "DOCUMENT_DOWNLOADED").doesNotContain("Contrato de Lia", "assinado");

        c.call("DELETE", "/api/documents/" + id, null).expect(204);
        assertThat(file(c, id).getStatus()).isEqualTo(404);
    }

    @Test
    void soVeDocumentoQuemPodeVerAPessoaEACategoria() {
        var c = newCompany();
        var other = newCompany();
        UUID sales = c.structure("DEPARTMENTS", "Vendas"), hr = c.structure("DEPARTMENTS", "RH");
        UUID manual = c.source("Cadastro manual");
        var lia = c.person(manual, Map.of("FULL_NAME", "Lia Dias", "DEPARTMENT", sales));
        var contract = id(send(c, "/api/documents", "c.pdf", PDF, Map.of("employeeId", lia, "categoryId", category(c, "Contrato de trabalho"))).expect(201).body());
        var medical = id(send(c, "/api/documents", "a.pdf", PDF, Map.of("employeeId", lia, "categoryId", category(c, "Atestado médico"))).expect(201).body());

        c.post("/api/roles", Map.of("name", "Arquivo", "permissions", List.of("PEOPLE_VIEW", "DOCUMENTS_VIEW", "DOCUMENTS_MANAGE"))).expect(201);
        var archivist = member(c, "Arquivo", Map.of("departmentIds", List.of(sales)));
        assertThat(archivist.get("/api/documents").get("total").asInt()).isEqualTo(1);
        assertThat(file(archivist, contract).getStatus()).isEqualTo(200);
        assertThat(file(archivist, medical).getStatus()).isEqualTo(404);
        archivist.put("/api/document-categories/" + category(c, "Atestado médico"), Map.of("name", "Atestado médico", "active", true)).expect(403);
        var elsewhere = member(c, "Arquivo", Map.of("departmentIds", List.of(hr)));
        assertThat(file(elsewhere, contract).getStatus()).isEqualTo(404);
        elsewhere.call("DELETE", "/api/documents/" + contract, null).expect(404);
        send(elsewhere, "/api/documents", "c.pdf", PDF, Map.of("employeeId", lia, "categoryId", category(c, "Outros"))).expect(404);
        assertThat(file(member(c, "Gestor", Map.of()), contract).getStatus()).isEqualTo(404);
        assertThat(file(member(c, "Consulta", Map.of()), contract).getStatus()).isEqualTo(403);
        assertThat(file(other, contract).getStatus()).isEqualTo(404);
        send(other, "/api/documents", "c.pdf", PDF, Map.of("employeeId", lia, "categoryId", category(other, "Outros"))).expect(404);
        send(c, "/api/documents", "c.pdf", PDF, Map.of("employeeId", lia, "categoryId", category(other, "Outros"))).expect(422);
    }

    @Test
    void processoEsperaOsDocumentosEQuemPediuPodeAnexar() {
        var c = newCompany();
        var asker = member(c, "Analista", Map.of());
        var person = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Lia Dias"));
        UUID needed = category(c, "Atestado médico");
        c.post("/api/process-templates", Map.of("name", "Afastamento", "active", true, "requestAssigneeId", me(c), "requiredDocuments", List.of(needed),
                "steps", List.of(Map.of("title", "Registrar", "days", 0, "approval", false)))).expect(201);
        UUID template = id(asker.get("/api/requests").get(0));
        var process = id(asker.post("/api/requests", Map.of("templateId", template, "employeeId", person)).expect(201).body());
        var view = c.get("/api/processes/" + process);
        assertThat(view.get("missingDocuments").toString()).contains("Atestado médico");
        UUID step = id(view.get("steps").get(0));
        assertThat(c.post("/api/tasks/" + step + "/status", Map.of("status", "DONE")).expect(409).body().get("detail").asString()).contains("Atestado médico");

        var doc = id(send(asker, "/api/documents", "a.pdf", PDF, Map.of("processId", process, "categoryId", needed)).expect(201).body());
        assertThat(file(asker, doc).getStatus()).as("quem enviou continua vendo").isEqualTo(200);
        assertThat(asker.get("/api/documents?process=" + process).get("total").asInt()).isEqualTo(1);
        assertThat(member(c, "Analista", Map.of()).get("/api/documents").get("total").asInt()).isZero();
        send(asker, "/api/documents", "a.pdf", PDF, Map.of("employeeId", person, "categoryId", needed)).expect(403);
        assertThat(c.get("/api/documents?employee=" + person).get("total").asInt()).isEqualTo(1);
        c.post("/api/tasks/" + step + "/status", Map.of("status", "DONE")).expect(204);
        asker.call("DELETE", "/api/documents/" + doc, null).expect(403);
        send(asker, "/api/documents", "a.pdf", PDF, Map.of("processId", process, "categoryId", needed)).expect(409);

        // O documento acompanha a pessoa quando cadastros repetidos são reunidos.
        var twin = id(c.post("/api/people", Map.of("sourceId", c.source("Cadastro manual"), "values", Map.of("FULL_NAME", "Lia Dias"), "sameName", true)).expect(201).body());
        c.post("/api/people/" + twin + "/merge", Map.of("otherId", person)).expect(204);
        assertThat(c.get("/api/documents?employee=" + twin).get("total").asInt()).isEqualTo(1);
        assertThat(file(c, doc).getStatus()).isEqualTo(200);
    }

    @Test
    void vencidosFaltandoEAutomacaoPelaValidade() {
        var c = newCompany();
        UUID manual = c.source("Cadastro manual");
        var lia = c.person(manual, Map.of("FULL_NAME", "Lia Dias", "HIRED_ON", "2020-01-10"));
        var gone = c.person(manual, Map.of("FULL_NAME", "Rui Reis", "HIRED_ON", "2020-01-10", "TERMINATED_ON", "2021-01-10", "STATUS", "TERMINATED"));
        category(c, "Certificado ou treinamento", false, true);
        UUID training = category(c, "Certificado ou treinamento");
        assertThat(c.get("/api/documents/missing").get("total").asInt()).as("desligado não conta").isEqualTo(1);
        c.post("/api/automations", Map.of("name", "Reciclagem", "active", true, "trigger", "DOCUMENT_DATE", "config", Map.of("days", -5, "category", training),
                "actions", List.of(Map.of("type", "CREATE_TASK", "text", "Marcar reciclagem", "days", 2)))).expect(201);
        send(c, "/api/documents", "t.pdf", PDF, Map.of("employeeId", lia, "categoryId", training, "expiresOn", TODAY.plusDays(5))).expect(201);
        send(c, "/api/documents", "t.pdf", PDF, Map.of("employeeId", gone, "categoryId", training, "expiresOn", TODAY.minusDays(5))).expect(201);
        var summary = c.get("/api/documents/summary");
        assertThat(summary.get("expiring").asInt()).isEqualTo(1);
        assertThat(summary.get("expired").asInt()).isZero();
        assertThat(summary.get("missing").asInt()).isZero();
        assertThat(c.get("/api/documents?state=expiring").get("total").asInt()).isEqualTo(1);
        automations.run();
        automations.run();
        var tasks = c.get("/api/tasks?scope=all&employee=" + lia).get("items");
        assertThat(tasks).hasSize(1);
        assertThat(tasks.get(0).get("title").asString()).isEqualTo("Marcar reciclagem");
        assertThat(c.get("/api/tasks?scope=all&employee=" + gone).get("items")).isEmpty();
    }
}
