package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.Gson;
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
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 仅真实独立MySQL测试库；OAuth替身仅验证本地协议，不是企微/微信真实验收。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(P0IntegrationIT.GatewayConfiguration.class)
class PersonnelIntegrationIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired Environment environment;
    private String base;
    private long auditStart;
    private static final Gson JSON = new Gson();
    private record Fixture(String id, String provider, String external) {}
    private record Actor(HttpClient client, String id, String csrf) {}

    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) { P0IntegrationIT.database(registry); }

    @BeforeEach void resetOnlyDedicatedTestDatabaseAndKeepImmutableAudit() {
        assertEquals("nux_buildcare_test", jdbc.queryForObject("SELECT DATABASE()", String.class));
        auditStart = jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM personnel_audit_events", Long.class);
        jdbc.update("DELETE FROM project_members");
        jdbc.update("DELETE FROM projects");
        jdbc.update("DELETE FROM p0_identity_invites");
        jdbc.update("DELETE FROM p0_user_identities");
        jdbc.update("DELETE FROM p0_users");
        base = "http://localhost:" + environment.getProperty("local.server.port") + "/api/v1";
    }

    @Test void anonymousAndFiveBusinessRolesCannotManagePersonnelEvenWithForgedRole() throws Exception {
        String id = UUID.randomUUID().toString();
        assertEquals(401, send(browser(), "GET", "/admin/users", null, null).statusCode());
        for (String role : List.of("PROJECT_MANAGER", "DESIGNER", "WORKER", "CUSTOMER", "AFTERSALES_REVIEWER")) {
            Actor user = login(seed(role, "wecom"));
            assertEquals(403, send(user.client(), "GET", "/admin/users?role=SUPER_ADMIN", null, null).statusCode(), role);
            assertEquals(403, send(user.client(), "POST", "/admin/users", input("CUSTOMER", "wechat", null, false), user.csrf()).statusCode(), role);
            assertEquals(403, send(user.client(), "PATCH", "/admin/users/" + id, input("ADMIN", "wecom", 1L, true), user.csrf()).statusCode(), role);
            assertEquals(403, send(user.client(), "DELETE", "/admin/users/" + id + "?expectedVersion=1&confirm=true", null, user.csrf()).statusCode(), role);
            assertEquals(403, send(user.client(), "GET", "/admin/audit-events", null, null).statusCode(), role);
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM personnel_audit_events WHERE id>?", Integer.class, auditStart));
    }

    @Test void adminCanCreateFiveBusinessRolesButCannotCreatePrivilegeOrManageSuperAdmin() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom"));
        for (String role : List.of("PROJECT_MANAGER", "DESIGNER", "WORKER", "CUSTOMER", "AFTERSALES_REVIEWER")) {
            HttpResponse<String> created = send(admin.client(), "POST", "/admin/users", input(role, "wechat", null, false), admin.csrf());
            assertEquals(201, created.statusCode(), role);
            assertFalse(json(created).get("bound").getAsBoolean());
        }
        for (String role : List.of("ADMIN", "SUPER_ADMIN"))
            assertEquals(403, send(admin.client(), "POST", "/admin/users", input(role, "wecom", null, true), admin.csrf()).statusCode());
        assertEquals(400, send(admin.client(), "POST", "/admin/users", input("MEMBER", "wechat", null, false), admin.csrf()).statusCode());
        Fixture root = seed("SUPER_ADMIN", "wecom");
        assertEquals(403, send(admin.client(), "PATCH", "/admin/users/" + root.id(), input("ADMIN", "wecom", 1L, true), admin.csrf()).statusCode());
        assertEquals(403, send(admin.client(), "PATCH", "/admin/users/" + root.id() + "/status", Map.of("status", "DISABLED", "expectedVersion", 1), admin.csrf()).statusCode());
        assertEquals(403, send(admin.client(), "DELETE", "/admin/users/" + root.id() + "?expectedVersion=1&confirm=true", null, admin.csrf()).statusCode());
        assertEquals(403, send(admin.client(), "GET", "/admin/audit-events", null, null).statusCode());
        assertEquals(403, send(admin.client(), "POST", "/admin/users", input("CUSTOMER", "wechat", null, false), null).statusCode());
    }

    @Test void adminPromotionRequiresBoundActiveAndConfirmationAndInvalidatesOldSession() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom"));
        Fixture target = seed("CUSTOMER", "wechat");
        Actor oldSession = login(target);
        assertCode(409, "PRIVILEGE_CONFIRMATION_REQUIRED", send(admin.client(), "PATCH", "/admin/users/" + target.id(), input("ADMIN", "wechat", 1L, false), admin.csrf()));
        assertEquals(200, send(admin.client(), "PATCH", "/admin/users/" + target.id(), input("ADMIN", "wechat", 1L, true), admin.csrf()).statusCode());
        assertCode(401, "PERMISSIONS_CHANGED", send(oldSession.client(), "GET", "/me", null, null));
        Actor newSession = login(target);
        assertEquals("ADMIN", json(send(newSession.client(), "GET", "/me", null, null)).get("role").getAsString());
        JsonObject unbound = json(send(admin.client(), "POST", "/admin/users", input("CUSTOMER", "wechat", null, false), admin.csrf()));
        assertCode(409, "BOUND_ACTIVE_USER_REQUIRED", send(admin.client(), "PATCH", "/admin/users/" + unbound.get("id").getAsString(), input("ADMIN", "wechat", 1L, true), admin.csrf()));
    }

    @Test void superAdminPromotionRequiresRealConfiguredWecomBinding() throws Exception {
        Actor root = login(seed("SUPER_ADMIN", "wecom"));
        Fixture wechat = seed("CUSTOMER", "wechat");
        assertCode(409, "WECOM_IDENTITY_REQUIRED", send(root.client(), "PATCH", "/admin/users/" + wechat.id(), input("SUPER_ADMIN", "wechat", 1L, true), root.csrf()));
        Fixture wecom = seed("DESIGNER", "wecom");
        assertEquals(200, send(root.client(), "PATCH", "/admin/users/" + wecom.id(), input("SUPER_ADMIN", "wecom", 1L, true), root.csrf()).statusCode());
        assertEquals("SUPER_ADMIN", jdbc.queryForObject("SELECT role FROM p0_users WHERE id=?", String.class, wecom.id()));
        assertCode(409, "SELF_ROLE_CHANGE_FORBIDDEN", send(root.client(), "PATCH", "/admin/users/" + root.id(), input("ADMIN", "wecom", 1L, true), root.csrf()));
    }

    @Test void disableRestoreAndSelfProtectionUseDatabaseStateOnEveryRequest() throws Exception {
        Actor root = login(seed("SUPER_ADMIN", "wecom"));
        Fixture fixture = seed("CUSTOMER", "wechat");
        Actor customer = login(fixture);
        assertEquals(200, send(root.client(), "PATCH", "/admin/users/" + fixture.id() + "/status", Map.of("status", "DISABLED", "expectedVersion", 1), root.csrf()).statusCode());
        assertCode(401, "ACCOUNT_DISABLED", send(customer.client(), "GET", "/me", null, null));
        assertEquals(200, send(root.client(), "PATCH", "/admin/users/" + fixture.id() + "/status", Map.of("status", "ACTIVE", "expectedVersion", 2), root.csrf()).statusCode());
        assertNotNull(login(fixture).csrf());
        assertCode(409, "SELF_DISABLE_FORBIDDEN", send(root.client(), "PATCH", "/admin/users/" + root.id() + "/status", Map.of("status", "DISABLED", "expectedVersion", 1), root.csrf()));
        assertCode(409, "SELF_DELETE_FORBIDDEN", send(root.client(), "DELETE", "/admin/users/" + root.id() + "?expectedVersion=1&confirm=true", null, root.csrf()));
    }

    @Test void currentManagerAndExclusiveReviewerGuardsUseRealProjectRelations() throws Exception {
        Actor root = login(seed("SUPER_ADMIN", "wecom"));
        Fixture manager = seed("PROJECT_MANAGER", "wecom");
        String project = project(manager.id());
        assertCode(409, "MANAGER_HANDOVER_REQUIRED", send(root.client(), "PATCH", "/admin/users/" + manager.id() + "/status", Map.of("status", "DISABLED", "expectedVersion", 1), root.csrf()));
        assertCode(409, "MANAGER_HANDOVER_REQUIRED", send(root.client(), "PATCH", "/admin/users/" + manager.id(), input("DESIGNER", "wecom", 1L, false), root.csrf()));
        assertCode(409, "MANAGER_HANDOVER_REQUIRED", send(root.client(), "DELETE", "/admin/users/" + manager.id() + "?expectedVersion=1&confirm=true", null, root.csrf()));
        Fixture designer = seed("DESIGNER", "wechat");
        jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)", project, designer.id());
        assertCode(409, "PROJECT_MEMBERSHIPS_PRESENT", send(root.client(), "PATCH", "/admin/users/" + designer.id(), input("AFTERSALES_REVIEWER", "wechat", 1L, false), root.csrf()));
        JsonObject directory = json(send(root.client(), "GET", "/admin/users/" + manager.id(), null, null));
        assertEquals(1, directory.get("managedProjectCount").getAsInt());
        assertFalse(directory.toString().contains(manager.external()));
    }

    @Test void versionConflictAndBoundIdentitySourceCannotBeOverwritten() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom"));
        Fixture person = seed("DESIGNER", "wechat");
        assertEquals(200, send(admin.client(), "PATCH", "/admin/users/" + person.id(), input("DESIGNER", "wechat", 1L, false), admin.csrf()).statusCode());
        assertCode(409, "VERSION_CONFLICT", send(admin.client(), "PATCH", "/admin/users/" + person.id(), input("DESIGNER", "wechat", 1L, false), admin.csrf()));
        assertCode(409, "IDENTITY_PROVIDER_LOCKED", send(admin.client(), "PATCH", "/admin/users/" + person.id(), input("DESIGNER", "wecom", 2L, false), admin.csrf()));
        assertEquals(400, send(admin.client(), "GET", "/admin/users?page=0", null, null).statusCode());
        assertEquals(0, json(send(admin.client(), "GET", "/admin/users?q=%25_%27", null, null)).get("total").getAsInt());
    }

    @Test void softDeletePreservesIdentityAndSnapshotsRemovesMembershipAndAuditIsImmutable() throws Exception {
        Actor root = login(seed("SUPER_ADMIN", "wecom"));
        Fixture manager = seed("PROJECT_MANAGER", "wecom"), target = seed("DESIGNER", "wechat");
        String project = project(manager.id());
        jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)", project, target.id());
        Actor oldSession = login(target);
        assertCode(409, "DELETE_CONFIRMATION_REQUIRED", send(root.client(), "DELETE", "/admin/users/" + target.id() + "?expectedVersion=1", null, root.csrf()));
        assertEquals(204, send(root.client(), "DELETE", "/admin/users/" + target.id() + "?expectedVersion=1&confirm=true", null, root.csrf()).statusCode());
        assertNotNull(jdbc.queryForObject("SELECT deleted_at FROM p0_users WHERE id=?", java.sql.Timestamp.class, target.id()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=?", Integer.class, target.id()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM project_members WHERE user_id=?", Integer.class, target.id()));
        assertEquals(404, send(root.client(), "GET", "/admin/users/" + target.id(), null, null).statusCode());
        assertEquals(401, send(oldSession.client(), "GET", "/me", null, null).statusCode());
        long audit = jdbc.queryForObject("SELECT MAX(id) FROM personnel_audit_events WHERE target_user_id=?", Long.class, target.id());
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE personnel_audit_events SET action='CHANGED' WHERE id=?", audit));
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM personnel_audit_events WHERE id=?", audit));
        jdbc.update("INSERT INTO p0_auth_audit(action,user_id) VALUES ('TEST_IMMUTABLE',?)", target.id());
        long authAudit = jdbc.queryForObject("SELECT MAX(id) FROM p0_auth_audit", Long.class);
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE p0_auth_audit SET action='CHANGED' WHERE id=?", authAudit));
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM p0_auth_audit WHERE id=?", authAudit));
        assertEquals(200, send(root.client(), "GET", "/admin/audit-events", null, null).statusCode());
        assertEquals(404, send(root.client(), "DELETE", "/admin/audit-events/" + audit, null, root.csrf()).statusCode());
    }

    @Test void managerIssuedInviteUsesOnlyHashesAndCanBindExactlyOnce() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom"));
        JsonObject target = json(send(admin.client(), "POST", "/admin/users", input("CUSTOMER", "wechat", null, false), admin.csrf()));
        String id = target.get("id").getAsString();
        HttpResponse<String> issued = send(admin.client(), "POST", "/admin/users/" + id + "/invites", Map.of("provider", "wechat", "expiresInMinutes", 60), admin.csrf());
        assertEquals(201, issued.statusCode());
        JsonObject invite = json(issued);
        String token = invite.get("token").getAsString(), code = invite.get("verificationCode").getAsString();
        assertTrue(token.matches("[A-Za-z0-9_-]{43}")); assertTrue(code.matches("[0-9]{8}"));
        assertEquals(Secrets.hash(token), jdbc.queryForObject("SELECT token_hash FROM p0_identity_invites WHERE id=?", String.class, invite.get("id").getAsString()));
        assertEquals(Secrets.hash(token + ":" + code), jdbc.queryForObject("SELECT verification_hash FROM p0_identity_invites WHERE id=?", String.class, invite.get("id").getAsString()));
        HttpResponse<String> metadata = send(admin.client(), "GET", "/admin/users/" + id + "/invites", null, null);
        assertFalse(metadata.body().contains(token)); assertFalse(metadata.body().contains(code));
        Actor customer = login(new Fixture(null, "wechat", "new-customer-" + UUID.randomUUID()));
        Map<String, String> consume = Map.of("token", token, "verificationCode", code);
        HttpResponse<String> bound = send(customer.client(), "POST", "/invites/consume", consume, customer.csrf());
        assertEquals(200, bound.statusCode());
        assertEquals(id, json(bound).get("userId").getAsString());
        assertEquals(409, send(customer.client(), "POST", "/invites/consume", consume, json(bound).get("csrfToken").getAsString()).statusCode());
        String audit = jdbc.queryForObject("SELECT CONCAT(COALESCE(before_snapshot,''),COALESCE(after_snapshot,'')) FROM personnel_audit_events WHERE target_user_id=? AND action='INVITE_ISSUED' ORDER BY id DESC LIMIT 1", String.class, id);
        assertFalse(audit.contains(token)); assertFalse(audit.contains(code));
    }

    @Test void explicitSecondProviderInvitationKeepsOnePersonAndAllTrueBindings() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom"));
        Fixture target = seed("CUSTOMER", "wecom");
        JsonObject invite = json(send(admin.client(), "POST", "/admin/users/" + target.id() + "/invites", Map.of("provider", "wechat"), admin.csrf()));
        Actor second = login(new Fixture(null, "wechat", "second-provider-" + UUID.randomUUID()));
        HttpResponse<String> bound = send(second.client(), "POST", "/invites/consume", Map.of("token", invite.get("token").getAsString(), "verificationCode", invite.get("verificationCode").getAsString()), second.csrf());
        assertEquals(200, bound.statusCode());
        assertEquals(target.id(), json(bound).get("userId").getAsString());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=?", Integer.class, target.id()));
        assertEquals("wecom", jdbc.queryForObject("SELECT preferred_provider FROM p0_users WHERE id=?", String.class, target.id()));
    }

    @Test void replacementAndExplicitRevocationInvalidateOldTokensAndSuperAdminInvitesFail() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom"));
        Fixture target = seed("CUSTOMER", "wechat");
        JsonObject first = json(send(admin.client(), "POST", "/admin/users/" + target.id() + "/invites", Map.of("provider", "wechat"), admin.csrf()));
        JsonObject second = json(send(admin.client(), "POST", "/admin/users/" + target.id() + "/invites", Map.of("provider", "wechat"), admin.csrf()));
        Actor unbound = login(new Fixture(null, "wechat", "revoked-" + UUID.randomUUID()));
        assertCode(410, "INVITE_REVOKED", send(unbound.client(), "POST", "/invites/consume", Map.of("token", first.get("token").getAsString(), "verificationCode", first.get("verificationCode").getAsString()), unbound.csrf()));
        assertEquals(204, send(admin.client(), "POST", "/admin/invites/" + second.get("id").getAsString() + "/revoke", null, admin.csrf()).statusCode());
        assertCode(410, "INVITE_REVOKED", send(unbound.client(), "POST", "/invites/consume", Map.of("token", second.get("token").getAsString(), "verificationCode", second.get("verificationCode").getAsString()), unbound.csrf()));
        assertEquals(400, send(admin.client(), "POST", "/admin/users/" + target.id() + "/invites", Map.of("provider", "wechat", "expiresInMinutes", 1441), admin.csrf()).statusCode());
        Actor root = login(seed("SUPER_ADMIN", "wecom"));
        assertCode(409, "INVITE_TARGET_UNAVAILABLE", send(root.client(), "POST", "/admin/users/" + root.id() + "/invites", Map.of("provider", "wecom"), root.csrf()));
    }

    @Test void concurrentSuperAdminsCannotDisableEachOtherLeavingNoValidSuperAdmin() throws Exception {
        Actor first = login(seed("SUPER_ADMIN", "wecom")), second = login(seed("SUPER_ADMIN", "wecom"));
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Integer>> tasks = List.of(
                    () -> send(first.client(), "PATCH", "/admin/users/" + second.id() + "/status", Map.of("status", "DISABLED", "expectedVersion", 1), first.csrf()).statusCode(),
                    () -> send(second.client(), "PATCH", "/admin/users/" + first.id() + "/status", Map.of("status", "DISABLED", "expectedVersion", 1), second.csrf()).statusCode());
            var outcomes = pool.invokeAll(tasks);
            List<Integer> codes = List.of(outcomes.get(0).get(), outcomes.get(1).get());
            assertEquals(1, codes.stream().filter(code -> code == 200).count());
            assertEquals(1, codes.stream().filter(code -> code == 401).count());
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM p0_users WHERE role='SUPER_ADMIN' AND status='ACTIVE' AND deleted_at IS NULL", Integer.class));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM personnel_audit_events WHERE action='PERSON_DISABLED' AND id>?", Integer.class, auditStart));
        } finally { pool.shutdownNow(); }
    }

    @Test void lastValidWecomSuperAdminIsProtectedEvenFromLegacyNonWecomSuperAdmin() throws Exception {
        Actor legacy = login(seed("SUPER_ADMIN", "wechat"));
        Fixture lastValid = seed("SUPER_ADMIN", "wecom");
        assertCode(409, "LAST_SUPER_ADMIN", send(legacy.client(), "PATCH", "/admin/users/" + lastValid.id() + "/status", Map.of("status", "DISABLED", "expectedVersion", 1), legacy.csrf()));
        assertCode(409, "LAST_SUPER_ADMIN", send(legacy.client(), "PATCH", "/admin/users/" + lastValid.id(), input("ADMIN", "wecom", 1L, true), legacy.csrf()));
        assertCode(409, "LAST_SUPER_ADMIN", send(legacy.client(), "DELETE", "/admin/users/" + lastValid.id() + "?expectedVersion=1&confirm=true", null, legacy.csrf()));
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM p0_users WHERE id=?", String.class, lastValid.id()));
    }

    @Test void validWecomSuperAdminCanRetireLegacyNonWecomSuperAdmins() throws Exception {
        Actor root = login(seed("SUPER_ADMIN", "wecom"));
        Fixture demoted = seed("SUPER_ADMIN", "wechat");
        assertEquals(200, send(root.client(), "PATCH", "/admin/users/" + demoted.id(), input("ADMIN", "wechat", 1L, true), root.csrf()).statusCode());
        assertEquals("ADMIN", jdbc.queryForObject("SELECT role FROM p0_users WHERE id=?", String.class, demoted.id()));

        Fixture disabled = seed("SUPER_ADMIN", "wechat");
        assertEquals(200, send(root.client(), "PATCH", "/admin/users/" + disabled.id() + "/status", Map.of("status", "DISABLED", "expectedVersion", 1), root.csrf()).statusCode());
        assertEquals("DISABLED", jdbc.queryForObject("SELECT status FROM p0_users WHERE id=?", String.class, disabled.id()));

        Fixture deleted = seed("SUPER_ADMIN", "wechat");
        assertEquals(204, send(root.client(), "DELETE", "/admin/users/" + deleted.id() + "?expectedVersion=1&confirm=true", null, root.csrf()).statusCode());
        assertNotNull(jdbc.queryForObject("SELECT deleted_at FROM p0_users WHERE id=?", java.sql.Timestamp.class, deleted.id()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM p0_users WHERE role='SUPER_ADMIN' AND status='ACTIVE' AND deleted_at IS NULL", Integer.class));
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM p0_users WHERE id=?", String.class, root.id()));
    }

    private PersonnelService.PersonInput input(String role, String provider, Long version, boolean confirmation) {
        return new PersonnelService.PersonInput("测试人员", "13800000000", role, provider, version, confirmation);
    }
    private Fixture seed(String role, String provider) {
        String id = UUID.randomUUID().toString(), external = "fixture-" + UUID.randomUUID();
        jdbc.update("INSERT INTO p0_users(id,display_name,role,status,preferred_provider) VALUES (?,'测试人员',?,'ACTIVE',?)", id, role, provider);
        jdbc.update("INSERT INTO p0_user_identities(id,user_id,provider,tenant_key,external_id) VALUES (?,?,?,?,?)", UUID.randomUUID().toString(), id, provider, "wecom".equals(provider) ? "test-corp" : "test-app", external);
        return new Fixture(id, provider, external);
    }
    private String project(String managerId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO projects(id,name,manager_id) VALUES (?,'守卫测试项目',?)", id, managerId);
        return id;
    }
    private Actor login(Fixture fixture) throws Exception {
        HttpClient browser = browser();
        JsonObject authorization = json(send(browser, "GET", "/auth/" + fixture.provider() + "/authorize", null, null));
        String state = null;
        for (String parameter : URI.create(authorization.get("authorizationUrl").getAsString()).getRawQuery().split("&"))
            if (parameter.startsWith("state=")) state = URLDecoder.decode(parameter.substring(6), StandardCharsets.UTF_8);
        assertNotNull(state);
        assertEquals(302, send(browser, "GET", "/auth/" + fixture.provider() + "/callback?code=" + fixture.external() + "&state=" + state, null, null).statusCode());
        JsonObject me = json(send(browser, "GET", "/me", null, null));
        return new Actor(browser, me.has("userId") ? me.get("userId").getAsString() : null, me.get("csrfToken").getAsString());
    }
    private HttpClient browser() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();
    }
    private HttpResponse<String> send(HttpClient browser, String method, String path, Object body, String csrf) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15));
        if (csrf != null) request.header("X-CSRF-Token", csrf);
        if (body != null) request.header("Content-Type", "application/json");
        return browser.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JSON.toJson(body))).build(), HttpResponse.BodyHandlers.ofString());
    }
    private JsonObject json(HttpResponse<String> response) { return JsonParser.parseString(response.body()).getAsJsonObject(); }
    private void assertCode(int status, String code, HttpResponse<String> response) {
        assertEquals(status, response.statusCode(), "接口状态不符，未打印可能含一次性交付材料的响应");
        assertEquals(code, json(response).get("code").getAsString());
    }
}
