package com.nexuspeople;

import com.nexuspeople.shared.TenantScope;
import jakarta.servlet.http.Cookie;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(IntegrationTest.CleanDatabase.class)
abstract class IntegrationTest {
    static final String PASSWORD = "uma-senha-bem-longa";
    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    @TestConfiguration
    static class CleanDatabase {
        @Bean
        FlywayMigrationStrategy cleanFirst() {
            return (Flyway flyway) -> { flyway.clean(); flyway.migrate(); };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient db;
    @Autowired TenantScope scope;
    @Autowired TransactionTemplate tx;

    record Response(int status, JsonNode body, Cookie session) {
        Response expect(int expected) {
            assertThat(status).as("status; corpo: %s", body).isEqualTo(expected);
            return this;
        }
    }

    /** Cada cliente usa um IP próprio, para o limite de tentativas de um teste não afetar os outros. */
    class Client {
        final String ip = "10.9." + SEQUENCE.get() / 250 + "." + (1 + SEQUENCE.getAndIncrement() % 250);
        Cookie session;

        Response call(String method, String path, Object body) {
            try {
                var request = request(HttpMethod.valueOf(method), path).with(csrf())
                        .with(r -> { r.setRemoteAddr(ip); return r; }).contentType(MediaType.APPLICATION_JSON);
                if (body != null) request.content(json.writeValueAsString(body));
                if (session != null) request.cookie(session);
                var response = mvc.perform(request).andReturn().getResponse();
                String text = response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
                return new Response(response.getStatus(), text.isBlank() ? null : json.readTree(text), response.getCookie("NEXUS_SESSION"));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        /** Corpo de um arquivo gerado, como texto. */
        String download(String path, Object body) {
            try {
                var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path).with(csrf()).cookie(session)
                        .contentType("application/json").content(json.writeValueAsString(body))).andReturn().getResponse();
                if (response.getStatus() != 200) throw new AssertionError(response.getStatus() + " " + response.getContentAsString());
                return response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        Response upload(UUID source, String name, byte[] content) {
            try {
                var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/imports")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", name, null, content)).param("sourceId", source.toString())
                        .with(csrf()).cookie(session)).andReturn().getResponse();
                String text = response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
                return new Response(response.getStatus(), text.isBlank() ? null : json.readTree(text), null);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        JsonNode get(String path) { return call("GET", path, null).expect(200).body(); }
        Response post(String path, Object body) { return call("POST", path, body); }
        Response put(String path, Object body) { return call("PUT", path, body); }

        Client login(String email, String password) {
            session = post("/api/session", Map.of("email", email, "password", password)).expect(204).session();
            return this;
        }

        Client accept(String token) {
            session = post("/api/invitations/accept", Map.of("token", token, "password", PASSWORD)).expect(204).session();
            return this;
        }

        UUID role(String name) {
            for (var r : get("/api/roles")) if (r.get("name").asString().equals(name)) return id(r);
            throw new AssertionError("perfil não encontrado: " + name);
        }

        UUID source(String name) {
            for (var s : get("/api/sources")) if (s.get("name").asString().equals(name)) return id(s);
            throw new AssertionError("fonte não encontrada: " + name);
        }

        UUID newSource(String name) {
            post("/api/sources", Map.of("name", name, "category", "PAYROLL", "method", "FILE", "active", true)).expect(201);
            return source(name);
        }

        UUID structure(String kind, String name) { return id(post("/api/structure/" + kind, Map.of("name", name)).expect(201).body()); }

        UUID person(UUID source, Map<String, ?> values) {
            return id(post("/api/people", Map.of("sourceId", source, "values", values)).expect(201).body());
        }

        JsonNode field(UUID person, String field) {
            for (var f : get("/api/people/" + person).get("fields")) if (f.get("field").asString().equals(field)) return f;
            throw new AssertionError(field);
        }
    }

    static UUID id(JsonNode node) { return UUID.fromString(node.get("id").asString()); }

    static String unique(String prefix) { return prefix + SEQUENCE.getAndIncrement(); }

    Client platform() { return new Client().login("raiz@nexus.test", "senha-da-raiz-123"); }

    /** Nova empresa com o administrador já dentro. */
    Client newCompany() {
        String token = platform().post("/api/platform/companies", Map.of("name", unique("Empresa "), "adminName", "Ana",
                "adminEmail", unique("ana") + "@empresa.test")).expect(201).body().get("token").asString();
        return new Client().accept(token);
    }

    Client newUser(Client admin, Map<String, Object> access) {
        var body = new java.util.HashMap<String, Object>(access);
        body.putIfAbsent("email", unique("pessoa") + "@empresa.test");
        body.putIfAbsent("name", "Pessoa");
        return new Client().accept(admin.post("/api/users", body).expect(201).body().get("token").asString());
    }
}
