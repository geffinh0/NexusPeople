package com.nexuspeople.access;

import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Mailer;
import com.nexuspeople.shared.NexusProperties;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
class SessionController {
    record Credentials(@NotBlank(message = "Informe o e-mail.") String email, @NotBlank(message = "Informe a senha.") String password) {}
    record PasswordChange(@NotBlank(message = "Informe a senha atual.") String current, @NotBlank(message = "Informe a nova senha.") String next) {}
    record CompanyChoice(@NotNull UUID tenantId) {}
    record Token(@NotBlank String token) {}
    record Acceptance(@NotBlank String token, @NotBlank(message = "Informe a senha.") String password) {}
    record EmailInput(@NotBlank(message = "Informe o e-mail.") String email) {}
    record User(UUID id, String email, String name, boolean platformAdmin) {}
    record View(User user, UUID tenantId, String roleName, Set<Permission> permissions, boolean scoped,
                List<SessionService.Membership> companies, boolean passwordByEmail) {}

    private final SessionService sessions;
    private final InvitationService invitations;
    private final PasswordResetService resets;
    private final Mailer mailer;
    private final boolean secure;

    SessionController(SessionService sessions, InvitationService invitations, PasswordResetService resets, Mailer mailer, NexusProperties properties) {
        this.sessions = sessions;
        this.invitations = invitations;
        this.resets = resets;
        this.mailer = mailer;
        this.secure = properties.cookieSecure();
    }

    @GetMapping("/api/session")
    @PreAuthorize("permitAll()")
    View current() {
        return Actor.current().map(a -> new View(new User(a.userId(), a.email(), a.name(), a.platformAdmin()), a.tenantId(), a.roleName(),
                        a.permissions(), !a.departmentIds().isEmpty() || !a.unitIds().isEmpty(), sessions.memberships(a.userId()), mailer.enabled()))
                .orElse(new View(null, null, null, Set.of(), false, List.of(), mailer.enabled()));
    }

    @PostMapping("/api/session")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void login(@Valid @RequestBody Credentials body, HttpServletResponse response) {
        String token = sessions.login(body.email(), body.password())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "E-mail ou senha incorretos."));
        setCookie(response, token, Duration.ofHours(SessionService.LIFETIME_HOURS));
    }

    @DeleteMapping("/api/session")
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@CookieValue(SessionFilter.COOKIE) String token, HttpServletResponse response) {
        sessions.logout(token);
        setCookie(response, "", Duration.ZERO);
    }

    @PutMapping("/api/session/company")
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void switchCompany(@CookieValue(SessionFilter.COOKIE) String token, @Valid @RequestBody CompanyChoice body) {
        sessions.switchCompany(token, body.tenantId());
    }

    @PutMapping("/api/session/password")
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changePassword(@CookieValue(SessionFilter.COOKIE) String token, @Valid @RequestBody PasswordChange body) {
        if (!sessions.changePassword(token, body.current(), body.next())) throw ApiException.invalid("A senha atual não confere.");
    }

    @PostMapping("/api/invitations/preview")
    @PreAuthorize("permitAll()")
    InvitationService.Preview preview(@Valid @RequestBody Token body) { return invitations.preview(body.token()); }

    @PostMapping("/api/invitations/accept")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void accept(@Valid @RequestBody Acceptance body, HttpServletResponse response) {
        String token = invitations.accept(body.token(), body.password()).orElseThrow(() -> ApiException.invalid(
                "Já existe uma conta com este e-mail e a senha não confere. Use a senha da sua conta."));
        setCookie(response, token, Duration.ofHours(SessionService.LIFETIME_HOURS));
    }

    /** A resposta é a mesma existindo ou não a conta. */
    @PostMapping("/api/password-resets")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void askPassword(@Valid @RequestBody EmailInput body) { resets.ask(body.email()); }

    @PostMapping("/api/password-resets/preview")
    @PreAuthorize("permitAll()")
    PasswordResetService.Preview previewReset(@Valid @RequestBody Token body) { return resets.preview(body.token()); }

    @PostMapping("/api/password-resets/accept")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void acceptReset(@Valid @RequestBody Acceptance body) { resets.accept(body.token(), body.password()); }

    @PostMapping("/api/platform/password-links")
    @PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
    PasswordResetService.Link platformReset(@Valid @RequestBody EmailInput body) { return resets.issueByPlatform(body.email()); }

    private void setCookie(HttpServletResponse response, String value, Duration age) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(SessionFilter.COOKIE, value)
                .httpOnly(true).secure(secure).sameSite("Lax").path("/").maxAge(age).build().toString());
    }
}
