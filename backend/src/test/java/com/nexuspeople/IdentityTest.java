package com.nexuspeople;

import com.nexuspeople.access.ActAs;
import com.nexuspeople.access.IdentityService;
import com.nexuspeople.access.InvitationService;
import com.nexuspeople.shared.ApiException;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;
import java.util.UUID;

import static com.nexuspeople.access.IdentityService.Provider.MICROSOFT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** O encaixe do login corporativo, sem nenhuma tela: quem ligar o login depois encontra estas garantias prontas. */
class IdentityTest extends IntegrationTest {
    @Autowired IdentityService identities;
    @Autowired InvitationService invitations;
    @Autowired ActAs actAs;

    private static IdentityService.External someone() { return new IdentityService.External(MICROSOFT, UUID.randomUUID().toString(), UUID.randomUUID().toString()); }

    private void link(Client c, IdentityService.External who) {
        var s = c.get("/api/session");
        actAs.run(UUID.fromString(s.get("tenantId").asString()), UUID.fromString(s.get("user").get("id").asString()), () -> identities.link(who));
    }

    private Client with(String token) {
        var c = new Client();
        c.session = new Cookie("NEXUS_SESSION", token);
        return c;
    }

    @Test
    void soEntraQuemLigouAContaEPerdeOAcessoJunto() {
        var c = newCompany();
        var user = newUser(c, Map.of("roleId", c.role("Consulta"), "name", "Lia"));
        var who = someone();
        assertThat(identities.open(who)).as("conta desconhecida").isEmpty();
        link(user, who);
        assertThat(identities.open(new IdentityService.External(MICROSOFT, "outro-diretorio", who.subject()))).isEmpty();
        var entered = with(identities.open(who).orElseThrow());
        assertThat(entered.get("/api/session").get("user").get("name").asString()).isEqualTo("Lia");
        assertThat(entered.get("/api/session").get("permissions")).isEqualTo(user.get("/api/session").get("permissions"));
        assertThat(c.get("/api/audit").toString()).contains("LOGIN_LINKED", "MICROSOFT");
        assertThatThrownBy(() -> link(c, who)).isInstanceOf(ApiException.class);

        UUID membership = null;
        for (var u : c.get("/api/users")) if (u.get("name").asString().equals("Lia")) membership = id(u);
        c.put("/api/users/" + membership, Map.of("name", "Lia", "roleId", c.role("Consulta"), "enabled", false)).expect(204);
        assertThat(identities.open(who)).isEmpty();
        assertThat(entered.get("/api/session").get("tenantId").isNull()).isTrue();
    }

    @Test
    void conviteLigaContaNovaMasNaoAtalhaContaExistente() {
        var c = newCompany();
        String email = unique("novo") + "@exemplo.test";
        var invite = Map.of("email", email, "name", "Rui", "roleId", c.role("Consulta"));
        String token = c.post("/api/users", invite).expect(201).body().get("token").asString();
        var who = someone();
        assertThat(with(invitations.accept(token, who)).get("/api/session").get("user").get("name").asString()).isEqualTo("Rui");
        assertThatThrownBy(() -> invitations.accept(token, who)).isInstanceOf(ApiException.class);
        assertThat(identities.open(who)).isPresent();

        var other = newCompany();
        var known = newUser(other, Map.of("roleId", other.role("Consulta")));
        String again = c.post("/api/users", Map.of("email", known.get("/api/session").get("user").get("email").asString(), "name", "Lia", "roleId", c.role("Consulta"))).expect(201).body().get("token").asString();
        assertThatThrownBy(() -> invitations.accept(again, someone())).hasMessageContaining("senha");
    }
}
