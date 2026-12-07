package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 使用真实独立 MySQL；身份平台仅用测试范围适配器验证本地协议，不构成真实 OAuth 验收。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(P0IntegrationIT.GatewayConfiguration.class)
class P0IntegrationIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired Environment environment;
    @Autowired InviteService invites;
    private String base;
    private long auditStart;

    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        String url = System.getenv("TEST_DB_URL");
        // 该测试会清空 P0 测试表，必须明确指定这个独立测试库，绝不回退到业务库。
        if (url == null || !url.matches("jdbc:mysql://[^/]+/nux_buildcare_test(?:[?].*)?"))
            throw new IllegalStateException("集成测试必须显式配置独立的 TEST_DB_URL，数据库必须为 nux_buildcare_test");
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> requiredEnvironment("TEST_DB_USERNAME"));
        registry.add("spring.datasource.password", () -> requiredEnvironment("TEST_DB_PASSWORD"));
        registry.add("server.servlet.session.cookie.secure", () -> "false");
        registry.add("p0.environment", () -> "development");
        registry.add("p0.public-base-url", () -> "http://localhost");
        registry.add("p0.wecom.corp-id", () -> "test-corp");
        registry.add("p0.wecom.agent-id", () -> "1000001");
        registry.add("p0.wecom.secret", () -> "test-only-upstream-secret");
        registry.add("p0.wecom.initial-admin-user-id", () -> "exact-admin");
        registry.add("p0.wechat.app-id", () -> "test-app");
        registry.add("p0.wechat.secret", () -> "test-only-upstream-secret");
    }
    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("缺少集成测试环境变量 " + name);
        return value;
    }
    @TestConfiguration(proxyBeanMethods = false) static class GatewayConfiguration {
        @Bean @Primary OAuthGateway localProtocolFixture() {
            return (provider, code, requestId) -> new OAuthGateway.ExternalIdentity(provider, provider == Provider.WECOM ? "test-corp" : "test-app", code);
        }
    }
    @BeforeEach void resetOnlyDedicatedTestDatabase() {
        assertEquals("nux_buildcare_test", jdbc.queryForObject("SELECT DATABASE()", String.class));
        auditStart = jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM p0_auth_audit", Long.class);
        jdbc.update("DELETE FROM project_members");
        jdbc.update("DELETE FROM projects");
        jdbc.update("DELETE FROM p0_oauth_diagnostics");
        jdbc.update("DELETE FROM p0_identity_invites");
        jdbc.update("DELETE FROM p0_user_identities");
        jdbc.update("DELETE FROM p0_users");
        base = "http://localhost:" + environment.getProperty("local.server.port") + "/api/v1";
    }
    @Test void healthAndStatusUseRealMySQLWhileExternalGatesStayUnverified() throws Exception {
        HttpClient client = browser();
        HttpResponse<String> health = get(client, "/health");
        assertEquals(200, health.statusCode());
        assertEquals(1, json(health).size());
        assertEquals("UP", json(health).get("status").getAsString());
        assertEquals(401, get(client, "/me").statusCode());
        JsonObject status = json(get(client, "/p0/status"));
        assertEquals(1, status.size());
        assertEquals(2, status.getAsJsonObject("capabilities").size());
        assertTrue(status.getAsJsonObject("capabilities").get("wecom").getAsBoolean());
        assertTrue(status.getAsJsonObject("capabilities").get("wechat").getAsBoolean());
        assertFalse(status.toString().contains("mysql"));
        assertFalse(status.toString().contains("checks"));
        assertEquals(401, get(client, "/p0/status/details").statusCode());
        assertEquals(404, post(client, "/invites", "{}", null).statusCode());
    }
    @Test void detailedDiagnosticsRequireBoundCurrentSuperAdminAndRecheckRoleAndStatus() throws Exception {
        HttpClient unbound = login("wechat", "unbound-diagnostics-viewer");
        assertEquals(403, get(unbound, "/p0/status/details").statusCode());
        String customerId = user("CUSTOMER");
        Invitation customerInvite = invite(customerId, Provider.WECHAT, "test-app", Instant.now().plusSeconds(3600));
        String csrf = json(get(unbound, "/me")).get("csrfToken").getAsString();
        assertEquals(200, post(unbound, "/invites/consume", customerInvite.body(), csrf).statusCode());
        assertEquals(403, get(unbound, "/p0/status/details?role=SUPER_ADMIN").statusCode());
        jdbc.update("UPDATE p0_users SET role='ADMIN' WHERE id=?", customerId);
        assertEquals(401, get(unbound, "/p0/status/details").statusCode());
        HttpClient exactAdmin = login("wecom", "exact-admin");
        HttpResponse<String> response = get(exactAdmin, "/p0/status/details");
        assertEquals(200, response.statusCode());
        JsonObject detailed = json(response);
        assertEquals("BLOCKED", detailed.get("overall").getAsString());
        assertEquals(52_428_800L, detailed.getAsJsonObject("storage").get("maxFileBytes").getAsLong());
        assertFalse(detailed.getAsJsonObject("storage").get("autoCleanupEnabled").getAsBoolean());
        assertEquals("LOCAL_VERIFIED", detailed.getAsJsonArray("checks").get(0).getAsJsonObject().get("status").getAsString());
        assertTrue(detailed.getAsJsonArray("checks").asList().stream().anyMatch(item -> "wecom_oauth".equals(item.getAsJsonObject().get("id").getAsString())
                && "CONFIGURED_UNVERIFIED".equals(item.getAsJsonObject().get("status").getAsString())));
        jdbc.update("UPDATE p0_users SET role='ADMIN' WHERE role='SUPER_ADMIN'");
        assertEquals(401, get(exactAdmin, "/p0/status/details").statusCode());
        jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE role='ADMIN'");
        assertEquals(401, get(exactAdmin, "/p0/status/details").statusCode());
    }
    @Test void callbackRequiresSameBrowserAndSingleUseStateAndDoesNotExposeExternalIdentity() throws Exception {
        HttpClient owner = browser();
        String state = authorizationState(owner, "wechat");
        assertEquals(400, get(browser(), "/auth/wechat/callback?code=test-openid&state=" + state).statusCode());
        HttpResponse<String> callback = get(owner, "/auth/wechat/callback?code=test-openid&state=" + state);
        assertEquals(302, callback.statusCode());
        assertEquals("/auth/result", callback.headers().firstValue("Location").orElseThrow());
        assertEquals(400, get(owner, "/auth/wechat/callback?code=test-openid&state=" + state).statusCode());
        HttpResponse<String> me = get(owner, "/me");
        assertTrue(json(me).get("authenticated").getAsBoolean());
        assertFalse(json(me).get("bound").getAsBoolean());
        assertFalse(me.body().contains("test-openid"));
        assertFalse(me.body().contains("test-only-upstream-secret"));
    }
    @Test void inviteNeedsCsrfBindsOnceAndDisabledUserLosesAccessImmediately() throws Exception {
        String target = user("CUSTOMER");
        Invitation invite = invite(target, Provider.WECHAT, "test-app", Instant.now().plusSeconds(3600));
        HttpClient client = login("wechat", "customer-openid");
        String csrf = json(get(client, "/me")).get("csrfToken").getAsString();
        assertEquals(403, post(client, "/invites/consume", invite.body(), null).statusCode());
        assertEquals(200, post(client, "/invites/consume", invite.body(), csrf).statusCode());
        JsonObject me = json(get(client, "/me"));
        assertTrue(me.get("bound").getAsBoolean());
        assertEquals("CUSTOMER", me.get("role").getAsString());
        assertEquals(409, post(client, "/invites/consume", invite.body(), me.get("csrfToken").getAsString()).statusCode());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM p0_identity_invites WHERE consumed_at IS NOT NULL", Integer.class));
        assertEquals(Secrets.hash(invite.token()), jdbc.queryForObject("SELECT token_hash FROM p0_identity_invites", String.class));
        jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?", target);
        assertEquals("ACCOUNT_DISABLED", json(get(client, "/me")).get("code").getAsString());
        assertEquals(401, get(client, "/me").statusCode());
    }
    @Test void wrongVerificationAttemptsPersistAndEventuallyLockTheInvite() throws Exception {
        Invitation invite = invite(user("CUSTOMER"), Provider.WECHAT, "test-app", Instant.now().plusSeconds(3600));
        HttpClient client = login("wechat", "guessing-openid");
        String csrf = json(get(client, "/me")).get("csrfToken").getAsString();
        String wrong = "{\"token\":\"" + invite.token() + "\",\"verificationCode\":\"00000000\"}";
        for (int i = 0; i < 5; i++) assertEquals(400, post(client, "/invites/consume", wrong, csrf).statusCode());
        assertEquals(5, jdbc.queryForObject("SELECT verification_attempts FROM p0_identity_invites", Integer.class));
        assertEquals(423, post(client, "/invites/consume", invite.body(), csrf).statusCode());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities", Integer.class));
    }
    @Test void expirationProviderMismatchAndSuperAdminInvitesAreRejected() {
        String target = user("CUSTOMER");
        Invitation expired = invite(target, Provider.WECHAT, "test-app", Instant.now().minusSeconds(1));
        AuthService.AuthContext customer = context(Provider.WECHAT, "test-app", "openid");
        assertEquals("INVITE_EXPIRED", assertThrows(ApiException.class, () -> invites.consume(customer, expired.token(), expired.code(), null)).code());
        Invitation otherProvider = invite(target, Provider.WECOM, "test-corp", Instant.now().plusSeconds(3600));
        assertEquals("INVITE_IDENTITY_MISMATCH", assertThrows(ApiException.class, () -> invites.consume(customer, otherProvider.token(), otherProvider.code(), null)).code());
        Invitation admin = invite(user("SUPER_ADMIN"), Provider.WECHAT, "test-app", Instant.now().plusSeconds(3600));
        assertEquals("INVITE_ROLE_FORBIDDEN", assertThrows(ApiException.class, () -> invites.consume(customer, admin.token(), admin.code(), null)).code());
    }
    @Test void concurrentConsumptionCommitsExactlyOneBindingAndOneAudit() throws Exception {
        Invitation invite = invite(user("CUSTOMER"), Provider.WECHAT, "test-app", Instant.now().plusSeconds(3600));
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<String>> tasks = new ArrayList<>();
            for (String external : List.of("concurrent-one", "concurrent-two")) tasks.add(() -> {
                try { invites.consume(context(Provider.WECHAT, "test-app", external), invite.token(), invite.code(), null); return "SUCCESS"; }
                catch (ApiException ex) { return ex.code(); }
            });
            List<String> outcomes = new ArrayList<>();
            for (var result : pool.invokeAll(tasks)) outcomes.add(result.get());
            assertEquals(1, outcomes.stream().filter("SUCCESS"::equals).count());
            assertEquals(1, outcomes.stream().filter("INVITE_ALREADY_USED"::equals).count());
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities", Integer.class));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM p0_auth_audit WHERE action='INVITE_CONSUMED' AND id>?", Integer.class, auditStart));
        } finally { pool.shutdownNow(); }
    }
    @Test void onlyExactConfiguredWecomUserCanBootstrapSuperAdmin() throws Exception {
        HttpClient wrongCase = login("wecom", "EXACT-ADMIN");
        assertFalse(json(get(wrongCase, "/me")).get("bound").getAsBoolean());
        HttpClient otherProvider = login("wechat", "exact-admin");
        assertFalse(json(get(otherProvider, "/me")).get("bound").getAsBoolean());
        HttpClient exact = login("wecom", "exact-admin");
        assertEquals("SUPER_ADMIN", json(get(exact, "/me")).get("role").getAsString());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM p0_users WHERE role='SUPER_ADMIN'", Integer.class));
    }
    private AuthService.AuthContext context(Provider provider, String tenant, String external) {
        return new AuthService.AuthContext(new AuthService.SessionIdentity(provider, tenant, external, null), null);
    }
    private record Invitation(String token, String code) {
        String body() { return "{\"token\":\"" + token + "\",\"verificationCode\":\"" + code + "\"}"; }
    }
    private Invitation invite(String userId, Provider provider, String tenant, Instant expires) {
        String token = Secrets.randomToken(), code = "13572468";
        jdbc.update("INSERT INTO p0_identity_invites(id,target_user_id,provider,tenant_key,token_hash,verification_hash,expires_at,issued_by) VALUES (?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(), userId, provider.id(), tenant, Secrets.hash(token), Secrets.hash(token + ":" + code), Timestamp.from(expires), "integration-test");
        return new Invitation(token, code);
    }
    private String user(String role) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO p0_users(id,display_name,role,status) VALUES (?,? ,?,'ACTIVE')", id, "集成测试人员", role);
        return id;
    }
    private HttpClient browser() { return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build(); }
    private HttpClient login(String provider, String external) throws Exception {
        HttpClient client = browser();
        assertEquals(302, get(client, "/auth/" + provider + "/callback?code=" + external + "&state=" + authorizationState(client, provider)).statusCode());
        return client;
    }
    private String authorizationState(HttpClient client, String provider) throws Exception {
        JsonObject result = json(get(client, "/auth/" + provider + "/authorize"));
        URI uri = URI.create(result.get("authorizationUrl").getAsString());
        for (String parameter : uri.getRawQuery().split("&")) if (parameter.startsWith("state=")) return URLDecoder.decode(parameter.substring(6), StandardCharsets.UTF_8);
        throw new AssertionError("授权地址缺少 state");
    }
    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
    private HttpResponse<String> post(HttpClient client, String path, String body, String csrf) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json");
        if (csrf != null) request.header("X-CSRF-Token", csrf);
        return client.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
    private JsonObject json(HttpResponse<String> response) { return JsonParser.parseString(response.body()).getAsJsonObject(); }
}
