package com.nexuspeople;

import com.nexuspeople.operations.NoticeMailer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class MailTest extends IntegrationTest {
    /** Servidor de e-mail mínimo, só para guardar o que chega. */
    private static final List<String> RECEIVED = new CopyOnWriteArrayList<>();
    private static volatile boolean down;
    private static final ServerSocket SERVER = listen();

    @Autowired NoticeMailer mailer;

    private static ServerSocket listen() {
        try {
            var server = new ServerSocket(0);
            Thread.startVirtualThread(() -> { while (!server.isClosed()) try { var s = server.accept(); Thread.startVirtualThread(() -> talk(s)); } catch (IOException e) { return; } });
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void talk(Socket socket) {
        try (socket; var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)); var out = socket.getOutputStream()) {
            if (down) return;
            out.write("220 teste\r\n".getBytes());
            for (String line; (line = in.readLine()) != null; ) {
                String reply = "250 ok";
                if (line.equals("QUIT")) reply = "221 tchau";
                if (line.contains("recusado")) reply = "550 nao existe";
                if (line.equals("DATA")) {
                    out.write("354 manda\r\n".getBytes());
                    var text = new StringBuilder();
                    while (!(line = in.readLine()).equals(".")) text.append(line).append('\n');
                    int body = text.indexOf("\n\n");
                    String headers = text.substring(0, body), content = text.substring(body + 2);
                    if (headers.contains("quoted-printable")) content = new String(jakarta.mail.internet.MimeUtility.decode(new java.io.ByteArrayInputStream(content.getBytes()), "quoted-printable").readAllBytes(), StandardCharsets.UTF_8);
                    if (headers.contains("base64")) content = new String(java.util.Base64.getMimeDecoder().decode(content), StandardCharsets.UTF_8);
                    RECEIVED.add(headers + "\n\n" + content);
                }
                out.write((reply + "\r\n").getBytes());
            }
        } catch (Exception e) {
            // a conexão caiu; o teste percebe pela falta da mensagem
        }
    }

    @DynamicPropertySource
    static void smtp(DynamicPropertyRegistry registry) {
        registry.add("nexus.mail.host", () -> "localhost");
        registry.add("nexus.mail.port", SERVER::getLocalPort);
        registry.add("nexus.mail.security", () -> "none");
        registry.add("nexus.mail.from", () -> "avisos@nexus.test");
        registry.add("nexus.public-url", () -> "https://pessoas.exemplo.test/");
    }

    @AfterAll
    static void close() throws IOException { SERVER.close(); }

    @BeforeEach
    void clear() { down = false; RECEIVED.clear(); }

    private static List<String> to(String email) { return RECEIVED.stream().filter(m -> m.contains("To: " + email)).toList(); }
    private static List<String> notices(Client c) { return to(email(c)).stream().filter(m -> m.contains("Avisos em")).toList(); }
    private static String email(Client c) { return c.get("/api/session").get("user").get("email").asString(); }

    private void notify(Client from, Client to, UUID person) {
        from.post("/api/tasks", Map.of("title", "Conferir ficha", "assigneeId", to.get("/api/session").get("user").get("id").asString(), "employeeId", person)).expect(201);
    }

    private void backdate(Client c) {
        UUID tenant = UUID.fromString(c.get("/api/session").get("tenantId").asString());
        tx.executeWithoutResult(t -> { scope.enter(null, tenant, false); db.sql("update notification set created_at = now() - interval '5 minutes' where emailed_at is null").update(); });
    }

    @Test
    void mensagemAoCandidatoSaiPreenchidaEFicaNaConversa() throws Exception {
        var c = newCompany();
        var vacancy = id(c.post("/api/vacancies", Map.of("title", "Analista $1", "openings", 1, "status", "OPEN")).expect(201).body());
        var ids = new java.util.ArrayList<UUID>();
        for (var x : List.of(Map.of("name", "Lia Dias {vaga}", "email", "lia@exemplo.test"), Map.of("name", "Rui", "email", "recusado@exemplo.test"), Map.of("name", "Sem E-mail")))
            ids.add(id(c.post("/api/vacancies/" + vacancy + "/candidates", x).expect(201).body()));
        var text = c.get("/api/candidate-templates").get(0);
        assertThat(c.get("/api/candidate-templates")).hasSize(3);
        var sent = c.post("/api/candidates/messages", Map.of("candidateIds", ids, "subject", "Vaga {vaga}", "body", "Olá, {nome}. {empresa} agradece.")).expect(200).body();
        assertThat(sent.get("sent").asInt()).isEqualTo(2);
        assertThat(sent.get("withoutEmail").asInt()).isEqualTo(1);
        assertThat(delivery(c, ids.get(0))).isEqualTo("SENT");
        assertThat(delivery(c, ids.get(1))).isEqualTo("REFUSED");
        var letter = to("lia@exemplo.test").getFirst();
        assertThat(letter).contains("Reply-To: " + email(c), "Olá, Lia.", "Analista $1").doesNotContain("{");
        assertThat(c.get("/api/audit").toString()).contains("CANDIDATE_MESSAGED").doesNotContain("agradece", "exemplo.test");
        down = true;
        c.post("/api/candidates/messages", Map.of("candidateIds", List.of(ids.get(0)), "subject", "De novo", "body", "x")).expect(200);
        assertThat(delivery(c, ids.get(0))).isEqualTo("FAILED");
        c.post("/api/candidate-templates", Map.of("name", text.get("name").asString().toUpperCase(), "subject", "a", "body", "b")).expect(409);
    }

    private static String delivery(Client c, UUID candidate) throws InterruptedException {
        for (int i = 0; ; i++) {
            String last = null;
            for (var e : c.get("/api/candidates/" + candidate).get("events")) if (e.get("kind").asString().equals("MESSAGE")) last = e.get("delivery").asString();
            if (!"PENDING".equals(last) || i > 100) return last;
            Thread.sleep(50);
        }
    }

    @Test
    void avisoVaiUmaVezSemNomeEQuemDesligouNaoRecebe() {
        var c = newCompany();
        var lia = newUser(c, Map.of("roleId", c.role("Gestor")));
        var quiet = newUser(c, Map.of("roleId", c.role("Gestor")));
        assertThat(lia.get("/api/notifications/email").get("available").asBoolean()).isTrue();
        lia.put("/api/notifications/email", Map.of("mode", "NOW")).expect(204);
        quiet.put("/api/notifications/email", Map.of("mode", "OFF")).expect(204);
        var person = c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", "Fulano Reservado"));
        notify(c, lia, person);
        notify(c, quiet, person);
        mailer.run();
        assertThat(notices(lia)).as("espera dois minutos, a pessoa pode ler antes").isEmpty();
        backdate(c);

        down = true;
        mailer.run();
        assertThat(notices(lia)).isEmpty();
        down = false;
        mailer.run();
        mailer.run();
        assertThat(notices(lia)).hasSize(1);
        assertThat(notices(lia).getFirst()).contains("https://pessoas.exemplo.test/", "Conferir ficha").doesNotContain("Fulano");
        assertThat(notices(quiet)).isEmpty();
    }

    @Test
    void esqueciASenhaSoRespondePorEmail() throws Exception {
        var c = newCompany();
        String email = unique("esqueci") + "@exemplo.test";
        newUser(c, Map.of("email", email, "name", "Rui", "roleId", c.role("Consulta")));
        for (int i = 0; i < 50 && to(email).isEmpty(); i++) Thread.sleep(100);
        RECEIVED.clear();
        new Client().post("/api/password-resets", Map.of("email", "ninguem@exemplo.test")).expect(204);
        var out = new Client();
        out.post("/api/password-resets", Map.of("email", email)).expect(204);
        out.post("/api/password-resets", Map.of("email", email)).expect(204);
        for (int i = 0; i < 50 && to(email).isEmpty(); i++) Thread.sleep(100);
        Thread.sleep(300);
        assertThat(RECEIVED).as("um só, e nada para quem não tem conta").hasSize(1);
        var link = java.util.regex.Pattern.compile("https://pessoas\\.exemplo\\.test/senha#(\\S+)").matcher(to(email).getFirst());
        assertThat(link.find()).isTrue();
        new Client().post("/api/password-resets/accept", Map.of("token", link.group(1), "password", "outra-senha-bem-longa")).expect(204);
        new Client().login(email, "outra-senha-bem-longa");
        for (int i = 0; i < 3; i++) out.post("/api/password-resets", Map.of("email", email)).expect(204);
        out.post("/api/password-resets", Map.of("email", email)).expect(429);
        // Com servidor de e-mail, quem administra não vê o link.
        for (var u : c.get("/api/users")) if (u.get("email").asString().equals(email)) {
            var answer = c.post("/api/users/" + id(u) + "/password-link", null).expect(200).body();
            assertThat(answer.get("emailed").asBoolean()).isTrue();
            assertThat(answer.get("token").isNull()).isTrue();
        }
    }

    @Test
    void conviteTambemVaiPorEmail() throws Exception {
        var c = newCompany();
        String email = unique("convite") + "@exemplo.test";
        var answer = c.post("/api/users", Map.of("email", email, "name", "Rui", "roleId", c.role("Consulta"))).expect(201).body();
        assertThat(answer.get("emailed").asBoolean()).isTrue();
        for (int i = 0; i < 50 && to(email).isEmpty(); i++) Thread.sleep(100);
        assertThat(to(email)).hasSize(1);
        assertThat(to(email).getFirst()).contains("https://pessoas.exemplo.test/convite#" + answer.get("token").asString());
    }

    @Test
    void enderecoRecusadoNaoTravaOsOutros() {
        var c = newCompany();
        String bad = unique("recusado") + "@exemplo.test";
        String token = c.post("/api/users", Map.of("email", bad, "name", "Rui", "roleId", c.role("Gestor"))).expect(201).body().get("token").asString();
        var refused = new Client();
        refused.session = refused.post("/api/invitations/accept", Map.of("token", token, "password", PASSWORD)).expect(204).session();
        var fine = newUser(c, Map.of("roleId", c.role("Gestor")));
        for (var u : List.of(refused, fine)) {
            u.put("/api/notifications/email", Map.of("mode", "NOW")).expect(204);
            notify(c, u, c.person(c.source("Cadastro manual"), Map.of("FULL_NAME", unique("Pessoa"))));
        }
        backdate(c);
        mailer.run();
        assertThat(notices(fine)).hasSize(1);
        assertThat(to(bad)).isEmpty();
    }
}
