package com.nexuspeople.access;

import com.nexuspeople.shared.ApiException;
import com.nexuspeople.shared.Audit;
import com.nexuspeople.shared.TenantScope;
import com.nexuspeople.shared.Vault;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class SessionService {
    static final String PASSWORD = "PASSWORD";
    static final int LIFETIME_HOURS = 12;
    static final int IDLE_MINUTES = 60;
    private static final int MAX_FAILURES_PER_ACCOUNT_AND_IP = 5;
    private static final int MAX_FAILURES_PER_IP = 50;

    private static final List<String> EASY = List.of("1234567", "7654321", "abcdefg", "qwerty", "asdfgh", "password", "senha123", "mudar123", "nexuspeople");

    record Membership(UUID tenantId, String company) {}
    record Account(UUID id, String email, String passwordHash, boolean platformAdmin) {}

    private final JdbcClient db;
    private final TenantScope scope;
    private final PasswordEncoder passwords;
    private final Audit audit;
    private final String decoyHash;

    SessionService(JdbcClient db, TenantScope scope, PasswordEncoder passwords, Audit audit) {
        this.db = db;
        this.scope = scope;
        this.passwords = passwords;
        this.audit = audit;
        this.decoyHash = passwords.encode(Vault.newToken());
    }

    static String normalizeEmail(String email) { return email.trim().toLowerCase(Locale.ROOT); }

    static void checkPasswordRules(String password) {
        if (password.length() < 10) throw ApiException.invalid("A senha precisa ter pelo menos 10 caracteres.");
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) throw ApiException.invalid("A senha pode ter no máximo 72 caracteres.");
        String plain = password.toLowerCase(Locale.ROOT);
        if (plain.chars().distinct().count() < 5 || EASY.stream().anyMatch(plain::contains))
            throw ApiException.invalid("Esta senha é fácil de adivinhar. Evite repetições e sequências; três ou quatro palavras juntas funcionam bem.");
    }

    /** Vazio quando as credenciais não conferem. Retorna em vez de lançar para que a falha registrada não sofra rollback. */
    @Transactional
    public Optional<String> login(String rawEmail, String password) {
        String email = normalizeEmail(rawEmail);
        assertNotThrottled(email);
        var account = findAccount(email);
        if (!passwordMatches(account, password)) {
            recordFailure(email);
            account.ifPresent(a -> auditEverywhere(a, "LOGIN_FAILED"));
            return Optional.empty();
        }
        db.sql("delete from login_failure where email = :email and ip = :ip")
                .param("email", Vault.sha256(email)).param("ip", ip()).update();
        return Optional.of(open(account.get(), null, PASSWORD));
    }

    /** Cada empresa a que a pessoa tem acesso vê o fato na própria auditoria; sem empresa, fica na da plataforma. */
    void auditEverywhere(Account account, String action) {
        scope.enter(account.id(), null, false);
        var companies = memberships(account.id());
        if (companies.isEmpty()) audit.write(null, account.id(), account.email(), action, null, null, Map.of());
        for (var company : companies) {
            scope.enter(account.id(), company.tenantId(), false);
            audit.write(company.tenantId(), account.id(), displayName(account, company.tenantId()), action, null, null, Map.of());
        }
    }

    /** Quem perdeu o acesso a todas as empresas não entra por uma conta externa. */
    Optional<String> openIfMember(Account account, String method) {
        scope.enter(account.id(), null, false);
        return memberships(account.id()).isEmpty() ? Optional.empty() : Optional.of(open(account, null, method));
    }

    /** Abre a sessão já na empresa indicada ou, sem indicação, na primeira a que a pessoa tem acesso. */
    String open(Account account, UUID preferredTenant, String method) {
        scope.enter(account.id(), null, account.platformAdmin());
        var companies = memberships(account.id());
        UUID tenant = preferredTenant != null ? preferredTenant
                : companies.stream().findFirst().map(Membership::tenantId).orElse(null);
        String token = Vault.newToken();
        db.sql("delete from user_session where expires_at < now()").update();
        db.sql("""
                insert into user_session (token_hash, user_id, tenant_id, expires_at, method)
                values (:hash, :user, cast(:tenant as uuid), now() + make_interval(hours => :hours), :method)""")
                .param("hash", Vault.sha256(token)).param("user", account.id()).param("method", method)
                .param("tenant", tenant == null ? null : tenant.toString()).param("hours", LIFETIME_HOURS).update();
        scope.enter(account.id(), tenant, account.platformAdmin());
        audit.write(tenant, account.id(), displayName(account, tenant), "LOGIN", null, null, method.equals(PASSWORD) ? Map.of() : Map.of("method", method));
        return token;
    }

    @Transactional
    public Optional<Actor> load(String token) {
        record Row(UUID userId, String email, boolean platformAdmin, UUID tenantId, boolean touch) {}
        byte[] hash = Vault.sha256(token);
        var row = db.sql("""
                select s.user_id, u.email, u.platform_admin, s.tenant_id, s.last_seen_at < now() - interval '1 minute' as touch
                from user_session s join app_user u on u.id = s.user_id
                where s.token_hash = :hash and s.expires_at > now()
                  and s.last_seen_at > now() - make_interval(mins => :idle)""")
                .param("hash", hash).param("idle", IDLE_MINUTES).query(Row.class).optional();
        if (row.isEmpty()) return Optional.empty();
        var s = row.get();
        if (s.touch()) db.sql("update user_session set last_seen_at = now() where token_hash = :hash").param("hash", hash).update();
        var none = new Actor(s.userId(), s.email(), s.email(), s.platformAdmin(), null, null, Set.of(), List.of(), List.of());
        if (s.tenantId() == null) return Optional.of(none);

        return Optional.of(member(s.userId(), s.email(), s.platformAdmin(), s.tenantId()).orElse(none));
    }

    /** O acesso atual de uma pessoa a uma empresa, para rotinas agendadas. Nunca com poderes de administrador geral. */
    @Transactional
    Optional<Actor> actor(UUID userId, UUID tenantId) {
        return member(userId, db.sql("select email from app_user where id = :id").param("id", userId).query(String.class).single(), false, tenantId);
    }

    private Optional<Actor> member(UUID userId, String email, boolean platformAdmin, UUID tenantId) {
        scope.enter(userId, tenantId, platformAdmin);
        return db.sql("""
                select m.display_name, r.name as role_name, r.permissions, m.department_ids, m.unit_ids
                from membership m join role r on r.id = m.role_id join tenant t on t.id = m.tenant_id
                where m.user_id = :user and m.tenant_id = :tenant and m.status = 'ACTIVE' and t.active""")
                .param("user", userId).param("tenant", tenantId)
                .query((rs, i) -> new Actor(userId, email, rs.getString("display_name"), platformAdmin, tenantId,
                        rs.getString("role_name"), permissions(rs.getArray("permissions")),
                        uuids(rs.getArray("department_ids")), uuids(rs.getArray("unit_ids"))))
                .optional();
    }

    /** Fora do contexto de qualquer empresa, onde a pessoa enxerga todos os seus vínculos; quem chama entra depois no que precisar. */
    @Transactional
    public List<Membership> memberships(UUID userId) {
        scope.enter(userId, null, false);
        return db.sql("""
                select m.tenant_id, t.name as company from membership m join tenant t on t.id = m.tenant_id
                where m.user_id = :user and m.status = 'ACTIVE' and t.active order by lower(t.name)""")
                .param("user", userId).query(Membership.class).list();
    }

    @Transactional
    public void switchCompany(String token, UUID tenantId) {
        var actor = Actor.require();
        if (memberships(actor.userId()).stream().noneMatch(m -> m.tenantId().equals(tenantId))) throw ApiException.notFound();
        db.sql("update user_session set tenant_id = :tenant where token_hash = :hash")
                .param("tenant", tenantId).param("hash", Vault.sha256(token)).update();
        scope.enter(actor.userId(), tenantId, actor.platformAdmin());
        audit.write(tenantId, actor.userId(), actor.name(), "COMPANY_ENTERED", null, null, Map.of());
    }

    @Transactional
    public void logout(String token) {
        db.sql("delete from user_session where token_hash = :hash").param("hash", Vault.sha256(token)).update();
        audit.record("LOGOUT", null, null, Map.of());
    }

    /** Vazio (falso) quando a senha atual não confere. Encerra as demais sessões da pessoa. */
    @Transactional
    public boolean changePassword(String token, String current, String next) {
        var actor = Actor.require();
        checkPasswordRules(next);
        assertNotThrottled(actor.email());
        if (!passwordMatches(findAccount(actor.email()), current)) {
            recordFailure(actor.email());
            audit.record("PASSWORD_CHANGE_FAILED", null, null, Map.of());
            return false;
        }
        db.sql("update app_user set password_hash = :hash where id = :id")
                .param("hash", passwords.encode(next)).param("id", actor.userId()).update();
        db.sql("delete from user_session where user_id = :id and token_hash <> :hash")
                .param("id", actor.userId()).param("hash", Vault.sha256(token)).update();
        audit.record("PASSWORD_CHANGED", null, null, Map.of());
        return true;
    }

    Optional<Account> findAccount(String email) {
        return db.sql("select id, email, password_hash, platform_admin from app_user where email = :email")
                .param("email", email).query(Account.class).optional();
    }

    /** Sempre calcula um hash, para que o tempo de resposta não revele se a conta existe. */
    boolean passwordMatches(Optional<Account> account, String password) {
        String hash = account.map(Account::passwordHash).orElse(null);
        return passwords.matches(password, hash == null ? decoyHash : hash) && hash != null;
    }

    void assertNotThrottled(String email) {
        db.sql("delete from login_failure where at < now() - interval '1 day'").update();
        record Counts(long account, long ip) {}
        var c = db.sql("""
                select count(*) filter (where email = :email) as account, count(*) as ip
                from login_failure where ip = :ip and at > now() - interval '15 minutes'""")
                .param("email", Vault.sha256(email)).param("ip", ip()).query(Counts.class).single();
        if (c.account() >= MAX_FAILURES_PER_ACCOUNT_AND_IP || c.ip() >= MAX_FAILURES_PER_IP)
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Muitas tentativas. Aguarde 15 minutos e tente de novo.");
    }

    void recordFailure(String email) {
        db.sql("insert into login_failure (email, ip) values (:email, :ip)")
                .param("email", Vault.sha256(email)).param("ip", ip()).update();
    }

    private String displayName(Account account, UUID tenant) {
        return db.sql("select display_name from membership where user_id = :user and tenant_id = cast(:tenant as uuid)")
                .param("user", account.id()).param("tenant", tenant == null ? null : tenant.toString())
                .query(String.class).optional().orElse(account.email());
    }

    private static String ip() { return String.valueOf(Audit.clientIp()); }

    static Set<Permission> permissions(Array array) throws SQLException {
        return Arrays.stream((String[]) array.getArray()).map(Permission::valueOf).collect(Collectors.toUnmodifiableSet());
    }

    static List<UUID> uuids(Array array) throws SQLException { return List.of((UUID[]) array.getArray()); }
}
