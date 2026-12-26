package com.nexuspeople;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class AccessTest extends IntegrationTest {
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping;

    @Test
    void todoEndpointDeclaraQuemPodeUsar() {
        mapping.getHandlerMethods().values().stream()
                .filter(h -> h.getBeanType().getPackageName().startsWith("com.nexuspeople"))
                .forEach(h -> assertThat(AnnotatedElementUtils.hasAnnotation(h.getMethod(), PreAuthorize.class)).as(h.toString()).isTrue());
    }

    @Test
    void semSessaoNadaResponde() throws Exception {
        assertThat(new Client().call("GET", "/api/people", null).status()).isEqualTo(401);
        assertThat(new Client().get("/api/session").get("user").isNull()).isTrue();
        assertThat(mvc.perform(post("/api/session").contentType("application/json").content("{}")).andReturn().getResponse().getStatus())
                .as("sem token CSRF").isEqualTo(403);
    }

    @Test
    void tokenCsrfNaoTrocaACadaRequisicao() throws Exception {
        var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/session").cookie(platform().session,
                new jakarta.servlet.http.Cookie("XSRF-TOKEN", "token-em-uso"))).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getCookie("XSRF-TOKEN")).isNull();
    }

    @Test
    void empresaVeSenhaErradaEOQueMudouNoAcesso() {
        var admin = newCompany();
        String email = unique("rita") + "@t.test";
        var it = admin.structure("DEPARTMENTS", "TI");
        newUser(admin, Map.of("email", email, "name", "Rita", "roleId", admin.role("Consulta")));
        new Client().post("/api/session", Map.of("email", email, "password", "errada")).expect(401);
        for (var u : admin.get("/api/users")) if (u.get("name").asString().equals("Rita"))
            admin.put("/api/users/" + id(u), Map.of("name", "Rita", "roleId", admin.role("Gestor"), "enabled", true, "departmentIds", List.of(it))).expect(204);
        String audit = admin.get("/api/audit").toString();
        assertThat(audit).contains("LOGIN_FAILED", "\"previousRole\":\"Consulta\"", "\"role\":\"Gestor\"", "toda a empresa", "\"reach\":\"TI\"");
        admin.post("/api/structure/DEPARTMENTS", Map.of("name", "Acordo 529.982.247-25 R$ 4.500,00")).expect(201);
        assertThat(admin.get("/api/audit").toString()).contains("Acordo").doesNotContain("529.982", "4.500");
    }

    @Test
    void quemTemAcessoRestritoNaoMexeEmPerfisESenhaObviaNaoPassa() {
        var admin = newCompany();
        var it = admin.structure("DEPARTMENTS", "TI");
        var restricted = newUser(admin, Map.of("roleId", admin.role("Administrador da empresa"), "departmentIds", List.of(it)));
        restricted.post("/api/roles", Map.of("name", "Novo", "permissions", List.of("PEOPLE_VIEW"))).expect(403);
        String token = admin.post("/api/users", Map.of("email", unique("y") + "@t.test", "name", "Y", "roleId", admin.role("Consulta"))).expect(201).body().get("token").asString();
        for (String weak : List.of("aaaaaaaaaaaa", "1234567890", "Senha12345", "qwertyuiop"))
            new Client().post("/api/invitations/accept", Map.of("token", token, "password", weak)).expect(422);
    }

    @Test
    void cookieDaSessaoEProtegido() {
        var cookie = platform().session;
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getSecure()).isTrue();
    }

    @Test
    void bloqueiaDepoisDeCincoSenhasErradas() {
        var client = new Client();
        var wrong = Map.of("email", "raiz@nexus.test", "password", "errada");
        for (int i = 0; i < 4; i++) client.post("/api/session", wrong).expect(401);
        client.login("raiz@nexus.test", "senha-da-raiz-123"); // acertar zera a contagem
        for (int i = 0; i < 5; i++) client.post("/api/session", wrong).expect(401);
        client.post("/api/session", wrong).expect(429);
        client.post("/api/session", Map.of("email", "raiz@nexus.test", "password", "senha-da-raiz-123")).expect(429);
    }

    @Test
    void sairInvalidaASessaoNoServidor() {
        var client = platform();
        client.call("DELETE", "/api/session", null).expect(204);
        client.call("GET", "/api/platform/companies", null).expect(401);
    }

    @Test
    void novaSenhaPorLinkEncerraSessoesENaoServeParaTomarContaDeOutraEmpresa() {
        var admin = newCompany();
        String email = unique("esqueceu") + "@t.test";
        var person = newUser(admin, Map.of("email", email, "name", "Lia", "roleId", admin.role("Gestor")));
        UUID user = null;
        for (var u : admin.get("/api/users")) if (u.get("email").asString().equals(email)) user = id(u);
        String old = admin.post("/api/users/" + user + "/password-link", null).expect(200).body().get("token").asString();
        String token = admin.post("/api/users/" + user + "/password-link", null).expect(200).body().get("token").asString();
        new Client().post("/api/password-resets/preview", Map.of("token", old)).expect(410);
        assertThat(new Client().post("/api/password-resets/preview", Map.of("token", token)).expect(200).body().get("email").asString()).isEqualTo(email);
        new Client().post("/api/password-resets/accept", Map.of("token", token, "password", "1234567890")).expect(422);
        person.get("/api/tasks");
        new Client().post("/api/password-resets/accept", Map.of("token", token, "password", "outra-senha-bem-longa")).expect(204);
        new Client().post("/api/password-resets/accept", Map.of("token", token, "password", "outra-senha-bem-longa")).expect(410);
        person.call("GET", "/api/tasks", null).expect(401);
        new Client().post("/api/session", Map.of("email", email, "password", PASSWORD)).expect(401);
        new Client().login(email, "outra-senha-bem-longa");
        assertThat(admin.get("/api/audit").toString()).contains("PASSWORD_LINK_ISSUED", "PASSWORD_RESET").doesNotContain(token);

        // Quem participa de outra empresa não pode ter o link mostrado a um administrador; o da plataforma gera, e fica registrado.
        var b = newCompany();
        String invite = b.post("/api/users", Map.of("email", email, "name", "Lia", "roleId", b.role("Consulta"))).expect(201).body().get("token").asString();
        new Client().post("/api/invitations/accept", Map.of("token", invite, "password", "outra-senha-bem-longa")).expect(204);
        admin.post("/api/users/" + user + "/password-link", null).expect(409);
        admin.post("/api/platform/password-links", Map.of("email", email)).expect(403);
        assertThat(platform().post("/api/platform/password-links", Map.of("email", email)).expect(200).body().get("token").asString()).isNotBlank();
        assertThat(b.get("/api/audit").toString()).contains("PASSWORD_LINK_BY_PLATFORM");
        platform().post("/api/platform/password-links", Map.of("email", "raiz@nexus.test")).expect(403);

        // Ninguém gera o próprio link nem o de quem pode mais.
        for (var u : admin.get("/api/users")) if (u.get("self").asBoolean()) admin.post("/api/users/" + id(u) + "/password-link", null).expect(403);
        new Client().post("/api/password-resets", Map.of("email", email)).expect(409); // sem servidor de e-mail
    }

    @Test
    void pedidoDeAcessoSoEAtendidoDepoisDoPerfilMudar() {
        var admin = newCompany();
        var person = newUser(admin, Map.of("name", "Rita", "roleId", admin.role("Consulta")));
        person.post("/api/access-requests", Map.of("permission", "PEOPLE_VIEW", "reason", "x")).expect(409);
        person.post("/api/access-requests", Map.of("permission", "TASKS_USE", "reason", "Cuidar das admissões")).expect(201);
        person.post("/api/access-requests", Map.of("permission", "TASKS_USE", "reason", "de novo")).expect(409);
        assertThat(admin.get("/api/notifications").toString()).contains("Rita pediu acesso");
        person.call("GET", "/api/access-requests", null).expect(403);
        var open = admin.get("/api/access-requests").get(0);
        admin.post("/api/access-requests/" + id(open), Map.of("granted", true)).expect(409);
        admin.post("/api/access-requests/" + id(open), Map.of("granted", false)).expect(422);
        admin.put("/api/users/" + open.get("membershipId").asString(), Map.of("name", "Rita", "roleId", admin.role("Gestor"), "enabled", true)).expect(204);
        admin.post("/api/access-requests/" + id(open), Map.of("granted", true)).expect(204);
        assertThat(admin.get("/api/access-requests")).isEmpty();
        assertThat(person.get("/api/access-requests/mine").get("requests").get(0).get("status").asString()).isEqualTo("GRANTED");
        assertThat(person.get("/api/notifications").toString()).contains("Acesso liberado");
        assertThat(newCompany().get("/api/access-requests/mine").get("requests")).isEmpty();
    }

    @Test
    void conviteServeUmaVezEExigeSenhaForte() {
        var admin = newCompany();
        String token = admin.post("/api/users", Map.of("email", unique("x") + "@t.test", "name", "X", "roleId", admin.role("Consulta")))
                .expect(201).body().get("token").asString();
        new Client().post("/api/invitations/accept", Map.of("token", token, "password", "curta")).expect(422);
        new Client().accept(token);
        new Client().post("/api/invitations/accept", Map.of("token", token, "password", PASSWORD)).expect(410);
    }

    @Test
    void contaExistenteSoEntraEmOutraEmpresaComASenhaDela() {
        var a = newCompany();
        var b = newCompany();
        String email = unique("multi") + "@t.test";
        var person = newUser(a, Map.of("email", email, "roleId", a.role("Consulta")));
        String token = b.post("/api/users", Map.of("email", email, "name", "Multi", "roleId", b.role("Gestor")))
                .expect(201).body().get("token").asString();

        new Client().post("/api/invitations/accept", Map.of("token", token, "password", "senha-de-outra-pessoa")).expect(422);
        assertThat(person.get("/api/session").get("companies")).hasSize(1);
        new Client().accept(token);
        var session = person.get("/api/session");
        assertThat(session.get("companies")).hasSize(2);
        assertThat(session.get("roleName").asString()).isEqualTo("Consulta");

        // O vínculo com a outra empresa não duplica linhas nem quebra a tela.
        var self = session.get("user").get("id").asString();
        person.call("PUT", "/api/session/company", Map.of("tenantId", b.get("/api/company").get("id").asString())).expect(204);
        var task = id(person.post("/api/tasks", Map.of("title", "Só uma", "assigneeId", self)).expect(201).body());
        assertThat(person.get("/api/tasks").get("items")).hasSize(1);
        assertThat(person.get("/api/tasks/" + task).get("creator").asString()).isEqualTo("Multi");
        person.call("PUT", "/api/session/company", Map.of("tenantId", a.get("/api/company").get("id").asString())).expect(204);

        String other = b.get("/api/company").get("id").asString();
        person.put("/api/session/company", Map.of("tenantId", other)).expect(204);
        assertThat(person.get("/api/session").get("roleName").asString()).isEqualTo("Gestor");
        String third = newCompany().get("/api/company").get("id").asString();
        person.put("/api/session/company", Map.of("tenantId", third)).expect(404);
    }

    @Test
    void ninguemConcedeMaisAcessoDoQueTem() {
        var admin = newCompany();
        admin.post("/api/roles", Map.of("name", "Suporte", "permissions", List.of("USERS_VIEW", "USERS_MANAGE", "ROLES_MANAGE"))).expect(201);
        var support = newUser(admin, Map.of("roleId", admin.role("Suporte")));

        support.post("/api/users", Map.of("email", unique("z") + "@t.test", "name", "Z", "roleId", support.role("Administrador da empresa"))).expect(403);
        support.post("/api/roles", Map.of("name", "Atalho", "permissions", List.of("AUDIT_VIEW"))).expect(403);
        support.put("/api/roles/" + support.role("Suporte"), Map.of("name", "Suporte", "permissions", List.of("USERS_VIEW"))).expect(403);
        for (var user : support.get("/api/users")) {
            support.put("/api/users/" + id(user), Map.of("name", "N", "roleId", support.role("Suporte"), "enabled", false)).expect(403);
        }
    }

    @Test
    void quemTemAcessoRestritoNaoConcedeAcessoIrrestrito() {
        var admin = newCompany();
        var finance = admin.structure("DEPARTMENTS", "Financeiro");
        var it = admin.structure("DEPARTMENTS", "TI");
        var restricted = newUser(admin, Map.of("roleId", admin.role("Administrador da empresa"), "departmentIds", List.of(finance)));
        var role = restricted.role("Consulta");
        restricted.post("/api/users", Map.of("email", unique("a") + "@t.test", "name", "A", "roleId", role)).expect(403);
        restricted.post("/api/users", Map.of("email", unique("a") + "@t.test", "name", "A", "roleId", role, "departmentIds", List.of(it))).expect(403);
        restricted.post("/api/users", Map.of("email", unique("a") + "@t.test", "name", "A", "roleId", role, "departmentIds", List.of(finance))).expect(201);
    }

    @Test
    void desativarUsuarioCortaOAcessoNaHora() {
        var admin = newCompany();
        var user = newUser(admin, Map.of("roleId", admin.role("Consulta"), "name", "Bruno"));
        user.get("/api/people");
        for (var u : admin.get("/api/users")) if (u.get("name").asString().equals("Bruno"))
            admin.put("/api/users/" + id(u), Map.of("name", "Bruno", "roleId", admin.role("Consulta"), "enabled", false)).expect(204);
        user.call("GET", "/api/people", null).expect(403);
    }

    @Test
    void suspenderEmpresaCortaOAcesso() {
        var admin = newCompany();
        var company = admin.get("/api/company").get("id").asString();
        platform().put("/api/platform/companies/" + company, Map.of("active", false)).expect(204);
        admin.call("GET", "/api/people", null).expect(403);
    }

    @Test
    void administradorGeralNaoVeDadosDasEmpresas() {
        newCompany();
        platform().call("GET", "/api/people", null).expect(403);
        newCompany().call("GET", "/api/platform/companies", null).expect(403);
    }

    @Test
    void empresasSaoIsoladasNaApi() {
        var a = newCompany();
        var b = newCompany();
        var source = a.source("Cadastro manual");
        var person = a.person(source, Map.of("FULL_NAME", "Pessoa da A"));
        var department = a.structure("DEPARTMENTS", "Dep A");

        assertThat(b.get("/api/people").get("total").asInt()).isZero();
        b.call("GET", "/api/people/" + person, null).expect(404);
        b.call("GET", "/api/people/" + person + "/history", null).expect(404);
        b.post("/api/people/" + person + "/sensitive", null).expect(404);
        var own = b.source("Cadastro manual");
        b.put("/api/people/" + person + "/values", Map.of("sourceId", own, "values", Map.of("FULL_NAME", "Invasão"))).expect(404);
        b.post("/api/people", Map.of("sourceId", source, "values", Map.of("FULL_NAME", "X"))).expect(422);
        b.post("/api/people", Map.of("sourceId", own, "values", Map.of("FULL_NAME", "X", "DEPARTMENT", department))).expect(422);
        b.put("/api/structure/DEPARTMENTS/" + department, Map.of("name", "Y")).expect(404);
        b.post("/api/users", Map.of("email", unique("q") + "@t.test", "name", "Q", "roleId", a.role("Consulta"))).expect(422);
        for (var entry : b.get("/api/audit")) assertThat(entry.toString()).doesNotContain(person.toString());
    }

    @Test
    void empresasSaoIsoladasNoBanco() {
        var a = newCompany();
        a.person(a.source("Cadastro manual"), Map.of("FULL_NAME", "Pessoa da A"));
        var tenantA = UUID.fromString(a.get("/api/company").get("id").asString());
        var tenantB = UUID.fromString(newCompany().get("/api/company").get("id").asString());

        assertThat(db.sql("select count(*) from employee").query(Long.class).single()).as("sem contexto").isZero();
        assertThat(visibleEmployees(tenantA)).isEqualTo(1);
        assertThat(visibleEmployees(tenantB)).isZero();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tx.executeWithoutResult(t -> {
            scope.enter(null, tenantB, false);
            db.sql("insert into employee (tenant_id, full_name) values (:t, 'X')").param("t", tenantA).update();
        })).hasMessageContaining("row-level security");
    }

    @Test
    void todaTabelaComEmpresaTemRls() {
        var unprotected = db.sql("""
                select c.relname from pg_class c join pg_attribute a on a.attrelid = c.oid and a.attname = 'tenant_id'
                where c.relkind = 'r' and c.relnamespace = 'public'::regnamespace and not c.relrowsecurity order by 1""")
                .query(String.class).list();
        assertThat(unprotected).as("exceções: lidas antes de haver contexto, sempre pelo hash do token")
                .containsExactly("invitation", "user_session");
    }

    @Test
    void auditoriaNaoPodeSerAlterada() {
        for (String sql : List.of("delete from audit_log", "update audit_log set action = 'X'", "delete from employee_change"))
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> db.sql(sql).update())
                    .hasRootCauseMessage("ERROR: permission denied for table " + (sql.contains("audit") ? "audit_log" : "employee_change"));
    }

    private long visibleEmployees(UUID tenant) {
        return tx.execute(t -> {
            scope.enter(null, tenant, false);
            return db.sql("select count(*) from employee").query(Long.class).single();
        });
    }
}
