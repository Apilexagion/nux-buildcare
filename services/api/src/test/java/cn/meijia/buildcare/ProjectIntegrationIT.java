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
import java.util.HashMap;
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

/** 隔离真实MySQL与HTTP回归；OAuth替身只验证本地协议，不是外部平台验收。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(P0IntegrationIT.GatewayConfiguration.class)
class ProjectIntegrationIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired Environment environment;
    @Autowired RegionCatalog regions;
    private static final Gson JSON = new Gson();
    private String base;
    private long auditStart;
    private record Fixture(String id, String provider, String external) {}
    private record Actor(HttpClient client, String id, String csrf) {}
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) { P0IntegrationIT.database(registry); }

    @BeforeEach void resetOnlyDedicatedDatabaseAndKeepImmutableAudit() {
        assertEquals("nux_buildcare_test", jdbc.queryForObject("SELECT DATABASE()", String.class));
        auditStart = jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM project_audit_events", Long.class);
        jdbc.update("DELETE FROM project_members"); jdbc.update("DELETE FROM projects");
        jdbc.update("DELETE FROM p0_identity_invites"); jdbc.update("DELETE FROM p0_user_identities"); jdbc.update("DELETE FROM p0_users");
        base = "http://localhost:" + environment.getProperty("local.server.port") + "/api/v1";
    }

    @Test void directoryRequiresBindingExcludesReviewerAndScopesAllOtherRoles() throws Exception {
        assertEquals(401, send(browser(), "GET", "/projects", null, null).statusCode());
        Actor unbound = login(new Fixture(null, "wechat", "unbound-" + UUID.randomUUID()));
        assertEquals(403, send(unbound.client(), "GET", "/projects", null, null).statusCode());
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom");
        JsonObject project = create(admin, manager.id(), "目录项目"); String id = id(project);
        assertEquals(1, json(send(admin.client(), "GET", "/projects", null, null)).get("total").getAsInt());
        assertEquals(1, json(send(login(manager).client(), "GET", "/projects", null, null)).get("total").getAsInt());
        for (String role : List.of("DESIGNER", "WORKER", "CUSTOMER", "PROJECT_MANAGER")) {
            Fixture outsider = seed(role, "wechat"); Actor actor = login(outsider);
            assertEquals(0, json(send(actor.client(), "GET", "/projects", null, null)).get("total").getAsInt(), role);
            assertEquals(403, send(actor.client(), "GET", "/projects/" + id, null, null).statusCode(), role);
            if (!"PROJECT_MANAGER".equals(role)) {
                jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)", id, outsider.id());
                assertEquals(1, json(send(actor.client(), "GET", "/projects", null, null)).get("total").getAsInt(), role);
            }
        }
        Actor reviewer = login(seed("AFTERSALES_REVIEWER", "wecom"));
        assertEquals(403, send(reviewer.client(), "GET", "/projects", null, null).statusCode());
        assertEquals(403, send(reviewer.client(), "GET", "/projects/" + id + "/members", null, null).statusCode());
    }

    @Test void managementCreatesUniqueProjectsAndCandidatesContainNoTelephone() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom");
        jdbc.update("UPDATE p0_users SET phone='13800000000' WHERE id=?", manager.id());
        Map<String, Object> input = input(manager.id(), "可创建项目"); input.put("code", "GC-UNIQUE");
        HttpResponse<String> created = send(admin.client(), "POST", "/projects", input, admin.csrf());
        assertEquals(201, created.statusCode()); assertEquals(1, json(created).get("version").getAsInt());
        assertEquals("贵州省", json(created).getAsJsonObject("region").get("provinceName").getAsString());
        JsonObject statistics=json(created).getAsJsonObject("statistics");
        for(String key:List.of("total","open","review","closed"))assertEquals(0,statistics.getAsJsonObject("rectifications").get(key).getAsLong());
        assertEquals(0,statistics.getAsJsonObject("hidden").get("photos").getAsLong());assertTrue(statistics.getAsJsonObject("aftersales").get("available").getAsBoolean());
        for(String key:List.of("total","pending","open","review","closed"))assertEquals(0,statistics.getAsJsonObject("aftersales").get(key).getAsLong());
        assertCode(409, "PROJECT_CONFLICT", send(admin.client(), "POST", "/projects", input, admin.csrf()));
        assertEquals(403, send(admin.client(), "POST", "/projects", input, null).statusCode());
        HttpResponse<String> pool = send(admin.client(), "GET", "/project-manager-candidates?q=13800000000", null, null);
        assertEquals(1, json(pool).get("total").getAsInt()); assertFalse(pool.body().contains("13800000000")); assertFalse(pool.body().contains("external"));
        Actor pm = login(manager);
        assertEquals(403, send(pm.client(), "GET", "/project-manager-candidates", null, null).statusCode());
        assertEquals(403, send(pm.client(), "POST", "/projects", input, pm.csrf()).statusCode());
        assertEquals(400, send(admin.client(), "GET", "/projects?page=0", null, null).statusCode());
        assertEquals(0, json(send(admin.client(), "GET", "/projects?q=%25_%27", null, null)).get("total").getAsInt());
        assertEquals(1, json(send(admin.client(), "GET", "/projects?status=PREPARING&pageSize=1", null, null)).get("total").getAsInt());
    }

    @Test void managerMustBeActiveTrulyBoundAndInManagerRole() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom"));
        Fixture unbound = seed("PROJECT_MANAGER", null), disabled = seed("PROJECT_MANAGER", "wecom"), wrong = seed("DESIGNER", "wecom");
        jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?", disabled.id());
        for (Fixture target : List.of(unbound, disabled, wrong))
            assertCode(409, "PROJECT_MANAGER_NOT_ELIGIBLE", send(admin.client(), "POST", "/projects", input(target.id(), "非法经理"), admin.csrf()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM projects", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM project_audit_events WHERE id>?", Integer.class, auditStart));
    }

    @Test void contactsAreCroppedAndOnlySuperAdminCanEditBaseWithoutBypassingDedicatedRoutes() throws Exception {
        Actor root = login(seed("SUPER_ADMIN", "wecom")), admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom");
        JsonObject project = create(root, manager.id(), "联系人项目"); String id = id(project); Actor pm = login(manager);
        for (Actor allowed : List.of(root, admin, pm)) assertTrue(json(send(allowed.client(), "GET", "/projects/" + id, null, null)).has("contactPhone"));
        Fixture member = seed("CUSTOMER", "wechat"); jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)", id, member.id());
        JsonObject visible = json(send(login(member).client(), "GET", "/projects/" + id, null, null));
        assertFalse(visible.has("contactPhone")); assertFalse(visible.has("contactName")); assertFalse(visible.getAsJsonObject("capabilities").get("manageMembers").getAsBoolean());
        Map<String, Object> edit = input(manager.id(), "已编辑"); edit.put("expectedVersion", 1); edit.remove("managerId"); edit.remove("status");
        assertEquals(403, send(admin.client(), "PATCH", "/projects/" + id, edit, admin.csrf()).statusCode());
        assertEquals(403, send(pm.client(), "PATCH", "/projects/" + id, edit, pm.csrf()).statusCode());
        edit.put("managerId", seed("PROJECT_MANAGER", "wecom").id());
        assertCode(409, "MANAGER_TRANSFER_REQUIRED", send(root.client(), "PATCH", "/projects/" + id, edit, root.csrf()));
        edit.remove("managerId"); edit.put("status", "PAUSED");
        assertCode(409, "PROJECT_STATUS_ROUTE_REQUIRED", send(root.client(), "PATCH", "/projects/" + id, edit, root.csrf()));
        edit.remove("status");
        assertEquals(200, send(root.client(), "PATCH", "/projects/" + id, edit, root.csrf()).statusCode());
        assertCode(409, "VERSION_CONFLICT", send(root.client(), "PATCH", "/projects/" + id, edit, root.csrf()));
    }

    @Test void regionNormalizationRejectsTamperingAndKeepsHistoricalSnapshotWhenNotEdited() throws Exception {
        Actor root = login(seed("SUPER_ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom");
        Map<String, Object> input = input(manager.id(), "地区项目"); Map<String, Object> region = region(); region.put("provinceName", "伪造省名"); input.put("region", region);
        assertEquals(400, send(root.client(), "POST", "/projects", input, root.csrf()).statusCode());
        region = region(); region.put("districtCode", "110101"); input.put("region", region);
        assertEquals(400, send(root.client(), "POST", "/projects", input, root.csrf()).statusCode());
        region = region(); region.put("dataVersion", "stale"); input.put("region", region);
        assertCode(409, "REGION_DATA_VERSION_CHANGED", send(root.client(), "POST", "/projects", input, root.csrf()));
        JsonObject created = create(root, manager.id(), "历史快照"); String id = id(created);
        Map<String, Object> old = region(); old.put("dataVersion", "historical-v1"); old.put("districtName", "历史区县名称");
        jdbc.update("UPDATE projects SET region_snapshot=? WHERE id=?", JSON.toJson(old), id);
        Map<String, Object> edit = input(manager.id(), "保留快照"); edit.remove("region"); edit.put("expectedVersion", 2);
        HttpResponse<String> changed = send(root.client(), "PATCH", "/projects/" + id, edit, root.csrf());
        assertEquals(200, changed.statusCode()); assertEquals("historical-v1", json(changed).getAsJsonObject("region").get("dataVersion").getAsString());
        assertEquals("历史区县名称", json(changed).getAsJsonObject("region").get("districtName").getAsString());
    }

    @Test void projectInputRejectsInvalidAreaDateFieldsAndStatus() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom");
        for (Map.Entry<String, Object> bad : Map.<String, Object>of("name", " ", "detailAddress", " ", "projectDate", "2026-02-30", "areaSquareMeters", "-1", "status", "REVIEW").entrySet()) {
            Map<String, Object> input = input(manager.id(), "字段校验"); input.put(bad.getKey(), bad.getValue());
            assertEquals(400, send(admin.client(), "POST", "/projects", input, admin.csrf()).statusCode(), bad.getKey());
        }
        for (String area : List.of("1.234", "1000000000000", "NaN", "1e3")) {
            Map<String, Object> input = input(manager.id(), "面积校验"); input.put("areaSquareMeters", area);
            assertEquals(400, send(admin.client(), "POST", "/projects", input, admin.csrf()).statusCode());
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM projects", Integer.class));
    }

    @Test void statusUsesFourIndependentValuesCsrfAndExpectedVersion() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom"); String id = id(create(admin, manager.id(), "项目状态")); Actor pm = login(manager);
        assertEquals(403, send(pm.client(), "PATCH", "/projects/" + id + "/status", Map.of("status", "PAUSED", "expectedVersion", 1), pm.csrf()).statusCode());
        long version = 1;
        for (String status : List.of("IN_PROGRESS", "COMPLETED", "PAUSED", "PREPARING")) {
            HttpResponse<String> changed = send(admin.client(), "PATCH", "/projects/" + id + "/status", Map.of("status", status, "expectedVersion", version), admin.csrf());
            assertEquals(200, changed.statusCode()); assertEquals(status, json(changed).get("status").getAsString()); assertEquals(++version, json(changed).get("version").getAsLong());
        }
        assertCode(409, "VERSION_CONFLICT", send(admin.client(), "PATCH", "/projects/" + id + "/status", Map.of("status", "PAUSED", "expectedVersion", 1), admin.csrf()));
        assertEquals(403, send(admin.client(), "PATCH", "/projects/" + id + "/status", Map.of("status", "PAUSED", "expectedVersion", version), null).statusCode());
    }

    @Test void membersAreAtomicRoleLimitedSearchableAndRemovalImmediatelyRevokesAccess() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom"); Actor pm = login(manager); String id = id(create(admin, manager.id(), "成员项目"));
        Fixture designer = seed("DESIGNER", "wechat"), worker = seed("WORKER", null), invalid = seed("ADMIN", "wecom");
        assertCode(409, "MEMBER_NOT_ELIGIBLE", send(pm.client(), "POST", "/projects/" + id + "/members", Map.of("userIds", List.of(designer.id(), invalid.id()), "expectedVersion", 1), pm.csrf()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM project_members WHERE project_id=? AND user_id=?", Integer.class, id, designer.id()));
        assertEquals(1, jdbc.queryForObject("SELECT version FROM projects WHERE id=?", Integer.class, id));
        assertEquals(1, json(send(pm.client(), "GET", "/projects/" + id + "/member-candidates?q=" + enc("工人"), null, null)).get("total").getAsInt());
        HttpResponse<String> added = send(pm.client(), "POST", "/projects/" + id + "/members", Map.of("userIds", List.of(designer.id(), worker.id()), "expectedVersion", 1), pm.csrf());
        assertEquals(200, added.statusCode()); assertEquals(2, json(added).get("version").getAsInt()); assertEquals(3, json(added).getAsJsonArray("items").size());
        Actor member = login(designer);
        assertEquals(403, send(member.client(), "GET", "/projects/" + id + "/member-candidates", null, null).statusCode());
        assertCode(409, "MANAGER_TRANSFER_REQUIRED", send(pm.client(), "DELETE", "/projects/" + id + "/members/" + manager.id() + "?expectedVersion=2&confirm=true", null, pm.csrf()));
        assertCode(409, "MEMBER_REMOVAL_CONFIRMATION_REQUIRED", send(pm.client(), "DELETE", "/projects/" + id + "/members/" + designer.id() + "?expectedVersion=2", null, pm.csrf()));
        assertEquals(200, send(pm.client(), "DELETE", "/projects/" + id + "/members/" + designer.id() + "?expectedVersion=2&confirm=true", null, pm.csrf()).statusCode());
        assertEquals(403, send(member.client(), "GET", "/projects/" + id, null, null).statusCode());
        assertEquals(0, json(send(member.client(), "GET", "/projects", null, null)).get("total").getAsInt());
    }

    @Test void concurrentTransfersHaveSingleWinnerPreserveHistoricalActorAndDiscloseFullBusinessIntegration() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture old = seed("PROJECT_MANAGER", "wecom"), one = seed("PROJECT_MANAGER", "wecom"), two = seed("PROJECT_MANAGER", "wecom");
        Actor oldActor = login(old); String id = id(create(admin, old.id(), "交接项目"));
        assertCode(409, "MANAGER_HANDOVER_REQUIRED", send(admin.client(), "PATCH", "/admin/users/" + old.id() + "/status", Map.of("status", "DISABLED", "expectedVersion", 1), admin.csrf()));
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Integer>> tasks = List.of(() -> send(admin.client(), "POST", "/projects/" + id + "/transfer", Map.of("managerId", one.id(), "reason", "交接一", "expectedVersion", 1), admin.csrf()).statusCode(), () -> send(admin.client(), "POST", "/projects/" + id + "/transfer", Map.of("managerId", two.id(), "reason", "交接二", "expectedVersion", 1), admin.csrf()).statusCode());
            var results = pool.invokeAll(tasks); List<Integer> codes = List.of(results.get(0).get(), results.get(1).get());
            assertEquals(1, codes.stream().filter(code -> code == 200).count()); assertEquals(1, codes.stream().filter(code -> code == 409).count());
        } finally { pool.shutdownNow(); }
        String winner = jdbc.queryForObject("SELECT manager_id FROM projects WHERE id=?", String.class, id);
        Actor newActor = login(winner.equals(one.id()) ? one : two);
        assertEquals(403, send(oldActor.client(), "GET", "/projects/" + id, null, null).statusCode());
        JsonObject detail = json(send(newActor.client(), "GET", "/projects/" + id, null, null));
        JsonObject coverage=detail.getAsJsonObject("transferCoverage");assertTrue(coverage.get("businessItemsIntegrated").getAsBoolean());assertEquals(List.of("rectifications","aftersales","todos"),new Gson().fromJson(coverage.getAsJsonArray("integratedModules"),List.class));assertEquals(0,coverage.getAsJsonArray("pendingModules").size());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM project_members WHERE project_id=? AND user_id=?", Integer.class, id, old.id()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM project_audit_events WHERE project_id=? AND action='PROJECT_MANAGER_TRANSFERRED'", Integer.class, id));
        String snapshot = jdbc.queryForObject("SELECT after_snapshot FROM project_audit_events WHERE project_id=? AND action='PROJECT_MANAGER_TRANSFERRED'", String.class, id);
        assertTrue(snapshot.contains("PROJECT_ACCESS_RECTIFICATIONS_AFTERSALES_AND_TODOS")); assertFalse(snapshot.contains("token"));
        assertEquals(200, send(admin.client(), "PATCH", "/admin/users/" + old.id() + "/status", Map.of("status", "DISABLED", "expectedVersion", 1), admin.csrf()).statusCode());
    }

    @Test void projectExternalCreationAndInviteConsumeAreAtomicAndNeverExposeCredentialInHistory() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom"); Actor pm = login(manager); String id = id(create(admin, manager.id(), "外部成员"));
        Map<String, Object> request = external("CUSTOMER", 1); HttpResponse<String> issued = send(pm.client(), "POST", "/projects/" + id + "/external-members", request, pm.csrf());
        assertEquals(201, issued.statusCode()); JsonObject body = json(issued), invite = body.getAsJsonObject("invitation"); String userId = body.getAsJsonObject("member").get("id").getAsString();
        String token = invite.get("token").getAsString(), code = invite.get("verificationCode").getAsString();
        assertEquals(Secrets.hash(token), jdbc.queryForObject("SELECT token_hash FROM p0_identity_invites WHERE id=? AND project_id=?", String.class, id(invite), id));
        assertEquals(Secrets.hash(token + ":" + code), jdbc.queryForObject("SELECT verification_hash FROM p0_identity_invites WHERE id=?", String.class, id(invite)));
        HttpResponse<String> summaries = send(pm.client(), "GET", "/projects/" + id + "/members/" + userId + "/invites", null, null);
        assertFalse(summaries.body().contains(token)); assertFalse(summaries.body().contains(code));
        Actor invited = login(new Fixture(null, "wechat", "project-consumer-" + UUID.randomUUID()));
        HttpResponse<String> consumed = send(invited.client(), "POST", "/invites/consume", Map.of("token", token, "verificationCode", code), invited.csrf());
        assertEquals(200, consumed.statusCode()); assertEquals(userId, json(consumed).get("userId").getAsString());
        assertEquals(200, send(invited.client(), "GET", "/projects/" + id, null, null).statusCode());
        assertEquals(409, send(invited.client(), "POST", "/invites/consume", Map.of("token", token, "verificationCode", code), json(consumed).get("csrfToken").getAsString()).statusCode());
        String history = String.join("", jdbc.queryForList("SELECT CONCAT(COALESCE(before_snapshot,''),COALESCE(after_snapshot,'')) FROM project_audit_events WHERE project_id=?", String.class, id));
        assertFalse(history.contains(token)); assertFalse(history.contains(code));
        assertFalse(new PersonnelService.IssuedInvite("id", "wechat", token, code, java.time.Instant.now(), "提示").toString().contains(token));
    }

    @Test void failedExternalCreationRollsBackPersonMemberInvitationAndAudit() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom"); String id = id(create(admin, manager.id(), "原子失败"));
        int users = jdbc.queryForObject("SELECT COUNT(*) FROM p0_users", Integer.class); long audit = jdbc.queryForObject("SELECT MAX(id) FROM project_audit_events", Long.class);
        Map<String, Object> bad = external("WORKER", 1); bad.put("expiresInMinutes", 1);
        assertEquals(400, send(admin.client(), "POST", "/projects/" + id + "/external-members", bad, admin.csrf()).statusCode());
        for (String role : List.of("ADMIN", "SUPER_ADMIN", "PROJECT_MANAGER", "AFTERSALES_REVIEWER"))
            assertEquals(403, send(admin.client(), "POST", "/projects/" + id + "/external-members", external(role, 1), admin.csrf()).statusCode());
        bad = external("CUSTOMER", 1); bad.remove("role");
        assertEquals(400, send(admin.client(), "POST", "/projects/" + id + "/external-members", bad, admin.csrf()).statusCode());
        assertEquals(users, jdbc.queryForObject("SELECT COUNT(*) FROM p0_users", Integer.class)); assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM project_members WHERE project_id=?", Integer.class, id));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM p0_identity_invites", Integer.class)); assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM project_audit_events WHERE id>?", Integer.class, audit));
    }

    @Test void scopedInvitesCannotBeReadOrRevokedFromAnotherProjectAndRequireActiveMembership() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture first = seed("PROJECT_MANAGER", "wecom"), second = seed("PROJECT_MANAGER", "wecom"), target = seed("CUSTOMER", null);
        String one = id(create(admin, first.id(), "邀请一")), two = id(create(admin, second.id(), "邀请二")); Actor pmOne = login(first), pmTwo = login(second);
        for (String p : List.of(one, two)) assertEquals(200, send(admin.client(), "POST", "/projects/" + p + "/members", Map.of("userIds", List.of(target.id()), "expectedVersion", 1), admin.csrf()).statusCode());
        String invite = fixtureInvite(one, target.id(), first.id());
        assertEquals(0, json(send(pmTwo.client(), "GET", "/projects/" + two + "/members/" + target.id() + "/invites", null, null)).getAsJsonArray("items").size());
        assertCode(404, "INVITE_NOT_FOUND", send(pmTwo.client(), "POST", "/projects/" + two + "/invites/" + invite + "/revoke", Map.of("expectedVersion", 2), pmTwo.csrf()));
        assertEquals(403, send(pmTwo.client(), "GET", "/projects/" + one + "/members/" + target.id() + "/invites", null, null).statusCode());
        jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?", target.id());
        assertCode(409, "INVITE_TARGET_UNAVAILABLE", send(pmOne.client(), "POST", "/projects/" + one + "/invites/" + invite + "/revoke", Map.of("expectedVersion", 2), pmOne.csrf()));
        assertCode(409, "INVITE_TARGET_UNAVAILABLE", send(pmOne.client(), "GET", "/projects/" + one + "/members/" + target.id() + "/invites", null, null));
    }

    @Test void removingMemberRevokesOnlyItsOwnProjectScopeInvites() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom"), target = seed("CUSTOMER", null);
        String one = id(create(admin, manager.id(), "移除邀请一")), two = id(create(admin, manager.id(), "移除邀请二"));
        for (String p : List.of(one, two)) assertEquals(200, send(admin.client(), "POST", "/projects/" + p + "/members", Map.of("userIds", List.of(target.id()), "expectedVersion", 1), admin.csrf()).statusCode());
        String own = fixtureInvite(one, target.id(), admin.id()), other = fixtureInvite(two, target.id(), admin.id()), global = fixtureInvite(null, target.id(), admin.id());
        assertEquals(200, send(admin.client(), "DELETE", "/projects/" + one + "/members/" + target.id() + "?expectedVersion=2&confirm=true", null, admin.csrf()).statusCode());
        assertNotNull(jdbc.queryForObject("SELECT revoked_at FROM p0_identity_invites WHERE id=?", java.sql.Timestamp.class, own));
        for (String keep : List.of(other, global)) assertNull(jdbc.queryForObject("SELECT revoked_at FROM p0_identity_invites WHERE id=?", java.sql.Timestamp.class, keep));
        assertCode(404, "PROJECT_MEMBER_NOT_FOUND", send(admin.client(), "GET", "/projects/" + one + "/members/" + target.id() + "/invites", null, null));
    }

    @Test void managerReissuingInviteRevokesOnlySameProjectAndProvider() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture first = seed("PROJECT_MANAGER", "wecom"), second = seed("PROJECT_MANAGER", "wecom"), target = seed("CUSTOMER", null);
        String one = id(create(admin, first.id(), "重签邀请一")), two = id(create(admin, second.id(), "重签邀请二")); Actor pm = login(first);
        assertEquals(200, send(admin.client(), "POST", "/projects/" + one + "/members", Map.of("userIds", List.of(target.id()), "expectedVersion", 1), admin.csrf()).statusCode());
        String own = fixtureInvite(one, target.id(), admin.id()), other = fixtureInvite(two, target.id(), admin.id()), global = fixtureInvite(null, target.id(), admin.id());
        HttpResponse<String> issued = send(pm.client(), "POST", "/projects/" + one + "/members/" + target.id() + "/invites", Map.of("provider", "wechat", "expectedVersion", 2), pm.csrf());
        assertEquals(201, issued.statusCode()); assertNotNull(jdbc.queryForObject("SELECT revoked_at FROM p0_identity_invites WHERE id=?", java.sql.Timestamp.class, own));
        for (String keep : List.of(other, global)) assertNull(jdbc.queryForObject("SELECT revoked_at FROM p0_identity_invites WHERE id=?", java.sql.Timestamp.class, keep));
        assertEquals(2, jdbc.queryForObject("SELECT version FROM projects WHERE id=?", Integer.class, one));
    }

    @Test void projectInvitesRejectAllExistingBindingsAndMultipleActualProjectGrantsEvenForAdmins() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom"), anotherManager = seed("PROJECT_MANAGER", "wecom"); Actor pm = login(manager);
        String one = id(create(admin, manager.id(), "首次绑定边界一")), two = id(create(admin, anotherManager.id(), "首次绑定边界二"));
        Fixture bound = seed("CUSTOMER", "wecom"), multiple = seed("WORKER", null), drift = seed("DESIGNER", null);
        for (Fixture target : List.of(bound, multiple, drift)) jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)", one, target.id());
        jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)", two, multiple.id());
        // 旧数据可能只有manager_id而没有成员行；真实授权集合必须覆盖该分支。
        jdbc.update("UPDATE projects SET manager_id=? WHERE id=?", drift.id(), two);
        for (Actor actor : List.of(admin, pm)) for (Fixture target : List.of(bound, multiple, drift))
            assertCode(409, "PROJECT_INVITE_REQUIRES_GLOBAL_MANAGEMENT", send(actor.client(), "POST", "/projects/" + one + "/members/" + target.id() + "/invites", Map.of("provider", "wechat", "expectedVersion", 1), actor.csrf()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM p0_identity_invites", Integer.class));
        // 全局管理员原路径仍可经核验为已有wecom人员追加wechat，不削减P1权限。
        JsonObject invite = json(send(admin.client(), "POST", "/admin/users/" + bound.id() + "/invites", Map.of("provider", "wechat"), admin.csrf()));
        Actor recipient = login(new Fixture(null, "wechat", "global-add-provider-" + UUID.randomUUID()));
        HttpResponse<String> consumed = consume(recipient, invite);
        assertEquals(200, consumed.statusCode()); assertEquals(bound.id(), json(consumed).get("userId").getAsString());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=?", Integer.class, bound.id()));
    }

    @Test void consumingScopedInviteRechecksAdditionalMembershipAndLegacyManagerGrant() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom"); Actor pm = login(manager);
        String one = id(create(admin, manager.id(), "消费授权一")), two = id(create(admin, manager.id(), "消费授权二"));
        for (String addedGrant : List.of("member", "manager")) {
            JsonObject external = json(send(pm.client(), "POST", "/projects/" + one + "/external-members", external("CUSTOMER", projectVersion(one)), pm.csrf()));
            String target = external.getAsJsonObject("member").get("id").getAsString();
            if ("member".equals(addedGrant)) jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)", two, target);
            else jdbc.update("UPDATE projects SET manager_id=? WHERE id=?", target, two);
            Actor recipient = login(new Fixture(null, "wechat", "changed-grant-" + UUID.randomUUID()));
            assertCode(403, "PROJECT_INVITE_SCOPE_CHANGED", consume(recipient, external.getAsJsonObject("invitation")));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=?", Integer.class, target));
        }
    }

    @Test void scopedConsumeRechecksEveryProviderBindingPreferredSourceAndBusinessRole() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom"); String project = id(create(admin, manager.id(), "消费身份边界"));
        for (String change : List.of("bound-wecom", "provider", "role", "disabled", "removed")) {
            JsonObject created = json(send(admin.client(), "POST", "/projects/" + project + "/external-members", external("CUSTOMER", projectVersion(project)), admin.csrf()));
            String target = created.getAsJsonObject("member").get("id").getAsString();
            switch (change) {
                case "bound-wecom" -> jdbc.update("INSERT INTO p0_user_identities(id,user_id,provider,tenant_key,external_id) VALUES (?,?,'wecom','test-corp',?)", UUID.randomUUID().toString(), target, "bound-elsewhere-" + UUID.randomUUID());
                case "provider" -> jdbc.update("UPDATE p0_users SET preferred_provider='wecom' WHERE id=?", target);
                case "role" -> jdbc.update("UPDATE p0_users SET role='PROJECT_MANAGER' WHERE id=?", target);
                case "disabled" -> jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?", target);
                case "removed" -> jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?", project, target);
            }
            Actor recipient = login(new Fixture(null, "wechat", "scope-state-" + UUID.randomUUID()));
            assertCode(403, "disabled".equals(change) ? "INVITE_TARGET_UNAVAILABLE" : "PROJECT_INVITE_SCOPE_CHANGED", consume(recipient, created.getAsJsonObject("invitation")));
            assertNull(jdbc.queryForObject("SELECT consumed_at FROM p0_identity_invites WHERE id=?", java.sql.Timestamp.class, id(created.getAsJsonObject("invitation"))));
        }
    }

    @Test void scopedConsumeRequiresActiveBoundAndStillAuthorizedIssuer() throws Exception {
        for (String change : List.of("disabled", "unbound", "demoted", "deleted")) {
            Fixture manager = seed("PROJECT_MANAGER", "wecom"); Actor admin = login(seed("ADMIN", "wecom")), pm = login(manager); String project = id(create(admin, manager.id(), "签发人边界"));
            JsonObject created = json(send(pm.client(), "POST", "/projects/" + project + "/external-members", external("WORKER", 1), pm.csrf()));
            switch (change) {
                case "disabled" -> jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?", manager.id());
                case "unbound" -> jdbc.update("DELETE FROM p0_user_identities WHERE user_id=?", manager.id());
                case "demoted" -> jdbc.update("UPDATE p0_users SET role='CUSTOMER' WHERE id=?", manager.id());
                case "deleted" -> jdbc.update("UPDATE p0_users SET deleted_at=NOW() WHERE id=?", manager.id());
            }
            Actor recipient = login(new Fixture(null, "wechat", "issuer-state-" + UUID.randomUUID()));
            assertCode(403, "PROJECT_INVITE_ISSUER_UNAVAILABLE", consume(recipient, created.getAsJsonObject("invitation")));
        }
    }

    @Test void transferringAwayAndBackNeverRevivesFormerManagersProjectInvites() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture original = seed("PROJECT_MANAGER", "wecom"), next = seed("PROJECT_MANAGER", "wecom"); Actor pm = login(original);
        String project = id(create(admin, original.id(), "永久失效交接")); JsonObject created = json(send(pm.client(), "POST", "/projects/" + project + "/external-members", external("CUSTOMER", 1), pm.csrf()));
        JsonObject invite = created.getAsJsonObject("invitation");
        assertEquals(200, send(admin.client(), "POST", "/projects/" + project + "/transfer", Map.of("managerId", next.id(), "reason", "移交", "expectedVersion", 2), admin.csrf()).statusCode());
        Actor recipient = login(new Fixture(null, "wechat", "old-manager-token-" + UUID.randomUUID()));
        assertCode(410, "INVITE_REVOKED", consume(recipient, invite));
        assertEquals(200, send(admin.client(), "POST", "/projects/" + project + "/transfer", Map.of("managerId", original.id(), "reason", "再次交回", "expectedVersion", 3), admin.csrf()).statusCode());
        assertCode(410, "INVITE_REVOKED", consume(recipient, invite));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=?", Integer.class, created.getAsJsonObject("member").get("id").getAsString()));
    }

    @Test void projectAuditIsManagementReadableImmutableAndNeverUsesPersonnelOnlyGate() throws Exception {
        Actor admin = login(seed("ADMIN", "wecom")); Fixture manager = seed("PROJECT_MANAGER", "wecom"); String id = id(create(admin, manager.id(), "真实审计")); Actor pm = login(manager);
        assertEquals(200, send(admin.client(), "GET", "/projects/" + id + "/audit-events", null, null).statusCode());
        assertEquals(200, send(admin.client(), "GET", "/project-audit-events?projectId=" + id, null, null).statusCode());
        assertEquals(403, send(admin.client(), "GET", "/admin/audit-events", null, null).statusCode());
        assertEquals(403, send(pm.client(), "GET", "/projects/" + id + "/audit-events", null, null).statusCode());
        long audit = jdbc.queryForObject("SELECT MAX(id) FROM project_audit_events WHERE project_id=?", Long.class, id);
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE project_audit_events SET action='CHANGED' WHERE id=?", audit));
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM project_audit_events WHERE id=?", audit));
    }

    private Map<String, Object> input(String managerId, String name) {
        Map<String, Object> value = new HashMap<>(); value.put("name", name); value.put("region", region()); value.put("managerId", managerId); value.put("status", "PREPARING"); value.put("detailAddress", "测试路1号"); value.put("projectDate", "2026-12-07"); value.put("contactName", "业务联系人"); value.put("contactPhone", "13800000001"); value.put("areaSquareMeters", "120.50"); value.put("projectType", "整改工程"); return value;
    }
    private Map<String, Object> region() { Map<String, Object> value = new HashMap<>(); value.put("dataVersion", regions.tree().dataVersion()); value.put("provinceCode", "520000"); value.put("cityCode", "520300"); value.put("districtCode", "520302"); value.put("manualCity", false); value.put("manualDistrict", false); return value; }
    private Map<String, Object> external(String role, long version) { Map<String, Object> value = new HashMap<>(); value.put("displayName", "项目外部成员"); value.put("role", role); value.put("preferredProvider", "wechat"); value.put("expectedVersion", version); return value; }
    private JsonObject create(Actor actor, String managerId, String name) throws Exception { HttpResponse<String> response = send(actor.client(), "POST", "/projects", input(managerId, name), actor.csrf()); assertEquals(201, response.statusCode(), "项目创建失败，响应可能包含联系人不在断言中打印"); return json(response); }
    private Fixture seed(String role, String provider) {
        String id = UUID.randomUUID().toString(), external = "fixture-" + UUID.randomUUID();
        jdbc.update("INSERT INTO p0_users(id,display_name,role,status,preferred_provider) VALUES (?,'测试人员',?,'ACTIVE',?)", id, role, provider == null ? "wechat" : provider);
        if (provider != null) jdbc.update("INSERT INTO p0_user_identities(id,user_id,provider,tenant_key,external_id) VALUES (?,?,?,?,?)", UUID.randomUUID().toString(), id, provider, "wecom".equals(provider) ? "test-corp" : "test-app", external);
        return new Fixture(id, provider, external);
    }
    private String fixtureInvite(String projectId, String targetId, String actor) { String id = UUID.randomUUID().toString(), token = Secrets.randomToken(); jdbc.update("INSERT INTO p0_identity_invites(id,target_user_id,provider,tenant_key,token_hash,verification_hash,expires_at,issued_by,project_id) VALUES (?,?,'wechat','test-app',?,?,DATE_ADD(NOW(),INTERVAL 1 HOUR),?,?)", id, targetId, Secrets.hash(token), Secrets.hash(token + ":12345678"), actor, projectId); return id; }
    private long projectVersion(String id) { return jdbc.queryForObject("SELECT version FROM projects WHERE id=?", Long.class, id); }
    private HttpResponse<String> consume(Actor recipient, JsonObject invite) throws Exception { return send(recipient.client(), "POST", "/invites/consume", Map.of("token", invite.get("token").getAsString(), "verificationCode", invite.get("verificationCode").getAsString()), recipient.csrf()); }
    private Actor login(Fixture fixture) throws Exception {
        HttpClient browser = browser(); JsonObject authorization = json(send(browser, "GET", "/auth/" + fixture.provider() + "/authorize", null, null)); String state = null;
        for (String parameter : URI.create(authorization.get("authorizationUrl").getAsString()).getRawQuery().split("&")) if (parameter.startsWith("state=")) state = URLDecoder.decode(parameter.substring(6), StandardCharsets.UTF_8);
        assertNotNull(state); assertEquals(302, send(browser, "GET", "/auth/" + fixture.provider() + "/callback?code=" + fixture.external() + "&state=" + state, null, null).statusCode());
        JsonObject me = json(send(browser, "GET", "/me", null, null)); return new Actor(browser, me.has("userId") ? me.get("userId").getAsString() : null, me.get("csrfToken").getAsString());
    }
    private HttpClient browser() { return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build(); }
    private HttpResponse<String> send(HttpClient browser, String method, String path, Object body, String csrf) throws Exception { var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15)); if (csrf != null) request.header("X-CSRF-Token", csrf); if (body != null) request.header("Content-Type", "application/json"); return browser.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JSON.toJson(body))).build(), HttpResponse.BodyHandlers.ofString()); }
    private String enc(String value) { return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private String id(JsonObject value) { return value.get("id").getAsString(); }
    private JsonObject json(HttpResponse<String> response) { return JsonParser.parseString(response.body()).getAsJsonObject(); }
    private void assertCode(int status, String code, HttpResponse<String> response) { assertEquals(status, response.statusCode(), "接口状态不符，不打印可能含一次性邀请材料的响应"); assertEquals(code, json(response).get("code").getAsString()); }
}
