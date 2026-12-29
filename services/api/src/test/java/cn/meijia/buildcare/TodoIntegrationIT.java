package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 待办必须随当前业务、经理关系及身份权限变化实时裁剪。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(P0IntegrationIT.GatewayConfiguration.class)
class TodoIntegrationIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired TodoService todos;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) { P0IntegrationIT.database(registry); }

    @Test void managerSeesOnlyOwnCurrentProjectsAndExistingRecordsWithMatchingPageTotals() {
        var manager = user("PROJECT_MANAGER"); var other = user("PROJECT_MANAGER");
        String own = project(manager.user().id()), foreign = project(other.user().id());
        String first = resource(own, manager.user().id()), second = resource(own, manager.user().id());
        todo(own, first, manager.user().id(), "WORK"); todo(own, second, manager.user().id(), "WORK");
        String invisible = resource(foreign, other.user().id()); todo(foreign, invisible, manager.user().id(), "WORK");
        todo(own, first, other.user().id(), "WORK");
        var page = todos.list(manager, "PENDING", 1, 1);
        assertEquals(2, page.total()); assertEquals(1, page.items().size());
        assertEquals(own, page.items().get(0).projectId());
        assertEquals(1, todos.list(manager, "PENDING", 2, 1).items().size());
        jdbc.update("UPDATE rectifications SET deleted_at=CURRENT_TIMESTAMP(6) WHERE id=?", first);
        assertEquals(1, todos.list(manager, "ALL", 1, 20).total());
        jdbc.update("UPDATE projects SET manager_id=? WHERE id=?", other.user().id(), own);
        assertEquals(0, todos.list(manager, "ALL", 1, 20).total());
    }

    @Test void reviewTodoBelongsToCurrentManagementRoleAndNeverTrustsCallerSuppliedRole() {
        var admin = user("ADMIN"); var manager = user("PROJECT_MANAGER");
        String project = project(manager.user().id()), record = resource(project, manager.user().id());
        todo(project, record, admin.user().id(), "REVIEW");
        assertEquals(1, todos.list(admin, "PENDING", 1, 20).total());
        jdbc.update("UPDATE p0_users SET role='DESIGNER' WHERE id=?", admin.user().id());
        assertEquals(401, assertThrows(ApiException.class, () -> todos.list(admin, "ALL", 1, 20)).status());
        var fresh = context(admin.user().id(), admin.identity().externalId(), "ADMIN");
        assertEquals(0, todos.list(fresh, "ALL", 1, 20).total());
    }

    @Test void disabledDeletedRemovedIdentityAndStalePermissionCannotReadTodoTitles() {
        var manager = user("PROJECT_MANAGER");
        String project = project(manager.user().id()); todo(project, resource(project, manager.user().id()), manager.user().id(), "WORK");
        jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?", manager.user().id());
        assertEquals(401, assertThrows(ApiException.class, () -> todos.list(manager, "ALL", 1, 20)).status());
        jdbc.update("UPDATE p0_users SET status='ACTIVE' WHERE id=?", manager.user().id());
        var fresh = context(manager.user().id(), manager.identity().externalId(), "PROJECT_MANAGER");
        assertEquals(1, todos.list(fresh, "ALL", 1, 20).total());
        jdbc.update("UPDATE p0_users SET deleted_at=CURRENT_TIMESTAMP(6) WHERE id=?", manager.user().id());
        assertEquals(401, assertThrows(ApiException.class, () -> todos.list(fresh, "ALL", 1, 20)).status());
        var detached = user("PROJECT_MANAGER");
        jdbc.update("DELETE FROM p0_user_identities WHERE user_id=?", detached.user().id());
        assertEquals(401, assertThrows(ApiException.class, () -> todos.list(detached, "ALL", 1, 20)).status());
    }

    @Test void dedicatedReviewerSeesOnlyActualAftersaleReviewAndInvalidQueriesAreRejected() {
        var reviewer = user("AFTERSALES_REVIEWER"); var admin = user("ADMIN");
        assertEquals(0, todos.list(reviewer, "ALL", 1, 20).total());
        assertEquals(400, assertThrows(ApiException.class, () -> todos.list(admin, "ANY", 1, 20)).status());
        assertEquals(400, assertThrows(ApiException.class, () -> todos.list(admin, "ALL", 0, 20)).status());
        assertEquals(400, assertThrows(ApiException.class, () -> todos.list(admin, "ALL", 1, 101)).status());
        assertEquals(403, assertThrows(ApiException.class, () -> todos.list(null, "ALL", 1, 20)).status());
    }

    @Test void aftersaleReviewerAndAdminVisibilityIsRecheckedByCurrentRole() {
        var manager=user("PROJECT_MANAGER");var reviewer=user("AFTERSALES_REVIEWER");var admin=user("ADMIN");
        String project=project(manager.user().id()),record=id();
        jdbc.update("INSERT INTO aftersales(id,project_id,title,area,description,responsible_id,initiator_id,before_file_ids) VALUES (?,?,'售后待审','一层','说明',?,?,'[]')",record,project,manager.user().id(),manager.user().id());
        for(var actor:java.util.List.of(reviewer,admin))jdbc.update("INSERT INTO work_todos(id,project_id,resource_type,resource_id,kind,assignee_user_id) VALUES (?,?,'AFTERSALE',?,'REVIEW',?)",id(),project,record,actor.user().id());
        assertEquals(0,todos.list(reviewer,"PENDING",1,20).total());
        jdbc.update("INSERT INTO aftersale_submissions(id,aftersale_id,project_id,submitted_by,attempt_number,repair_cause,repair_method,repair_result,after_file_ids) VALUES (?,?,?,?,1,'原因','方法','结果','[]')",id(),record,project,manager.user().id());
        String rectification=resource(project,manager.user().id());todo(project,rectification,reviewer.user().id(),"REVIEW");
        assertEquals(1,todos.list(reviewer,"PENDING",1,20).total());assertEquals("AFTERSALE",todos.list(reviewer,"PENDING",1,20).items().get(0).resourceType());assertEquals(0,todos.list(admin,"PENDING",1,20).total());
        jdbc.update("UPDATE p0_users SET role='ADMIN' WHERE id=?",reviewer.user().id());assertEquals(401,assertThrows(ApiException.class,()->todos.list(reviewer,"ALL",1,20)).status());
        var fresh=context(reviewer.user().id(),reviewer.identity().externalId(),"AFTERSALES_REVIEWER");assertEquals(1,todos.list(fresh,"ALL",1,20).total());assertEquals("RECTIFICATION",todos.list(fresh,"ALL",1,20).items().get(0).resourceType());
        jdbc.update("UPDATE projects SET deleted_at=CURRENT_TIMESTAMP(6) WHERE id=?",project);assertEquals(0,todos.list(fresh,"ALL",1,20).total());
    }

    @Test void assignedMemberSeesOnlyOwnCurrentRectificationWorkTodos() {
        var manager=user("PROJECT_MANAGER");var worker=user("WORKER");var outsider=user("WORKER");
        String project=project(manager.user().id());
        jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)",project,worker.user().id());
        String mine=resource(project,worker.user().id()),managed=resource(project,manager.user().id());
        todo(project,mine,worker.user().id(),"WORK");todo(project,managed,manager.user().id(),"WORK");
        todo(project,mine,outsider.user().id(),"WORK");
        var page=todos.list(worker,"PENDING",1,20);
        assertEquals(1,page.total());assertEquals(mine,page.items().get(0).resourceId());
        jdbc.update("UPDATE rectifications SET responsible_id=? WHERE id=?",manager.user().id(),mine);
        assertEquals(0,todos.list(worker,"PENDING",1,20).total());
        jdbc.update("UPDATE rectifications SET responsible_id=? WHERE id=?",worker.user().id(),mine);
        jdbc.update("UPDATE projects SET status='PAUSED' WHERE id=?",project);
        assertEquals(0,todos.list(worker,"PENDING",1,20).total());
    }

    private AuthService.AuthContext user(String role) {
        assertEquals("nux_buildcare_test", jdbc.queryForObject("SELECT DATABASE()", String.class));
        String id = id(), external = id();
        jdbc.update("INSERT INTO p0_users(id,display_name,role,status,preferred_provider) VALUES (?,?,?,'ACTIVE','wecom')", id, "待办测试人员", role);
        jdbc.update("INSERT INTO p0_user_identities(id,user_id,provider,tenant_key,external_id) VALUES (?,?,'wecom','test-corp',?)", id(), id, external);
        return context(id, external, role);
    }
    private AuthService.AuthContext context(String id, String external, String claimedRole) {
        long version = jdbc.queryForObject("SELECT permission_version FROM p0_users WHERE id=?", Long.class, id);
        return new AuthService.AuthContext(new AuthService.SessionIdentity(Provider.WECOM, "test-corp", external, id, version), new IdentityStore.User(id, "待办测试人员", claimedRole, "ACTIVE", version));
    }
    private String project(String manager) {
        String id = id(); jdbc.update("INSERT INTO projects(id,name,manager_id) VALUES (?,'待办测试项目',?)", id, manager); return id;
    }
    private String resource(String project, String manager) {
        String id = id(); jdbc.update("INSERT INTO rectifications(id,project_id,title,area,requirement,responsible_id,initiator_id,before_file_ids) VALUES (?,?,'待办整改','测试位置','测试要求',?,?,'[]')", id, project, manager, manager); return id;
    }
    private void todo(String project, String resource, String assignee, String kind) {
        jdbc.update("INSERT INTO work_todos(id,project_id,resource_type,resource_id,kind,assignee_user_id) VALUES (?,?,'RECTIFICATION',?,?,?)", id(), project, resource, kind, assignee);
    }
    private static String id() { return UUID.randomUUID().toString(); }
}
