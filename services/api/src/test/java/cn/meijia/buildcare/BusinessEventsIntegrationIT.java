package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** 新空库真实事件/待办回归；只检查持久化，不调用通知平台。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(P0IntegrationIT.GatewayConfiguration.class)
class BusinessEventsIntegrationIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired BusinessEvents events;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) { P0IntegrationIT.database(registry); }

    @Test void businessRollbackAlsoRollsBackEventsTodoAndOutbox() {
        String manager = user("PROJECT_MANAGER", "wecom"), resource = id(), project = project(manager);
        assertThrows(IllegalStateException.class, () -> transactions.executeWithoutResult(tx -> {
            lock(); events.publish("CREATED", project, "RECTIFICATION", resource, manager, manager, manager);
            throw new IllegalStateException("fixture rollback");
        }));
        assertEquals(0, count("business_events", "resource_id", resource));
        assertEquals(0, count("work_todos", "resource_id", resource));
        assertEquals(0, count("notification_outbox", "recipient_user_id", manager));
        assertThrows(IllegalStateException.class, () -> events.publish("CREATED", project, "RECTIFICATION", resource, manager, manager, manager));
    }

    @Test void lifecycleProducesCurrentWorkReviewTodosAndImmutableHistoryWithoutSending() {
        String manager = user("PROJECT_MANAGER", "wecom"), admin = user("ADMIN", "wecom"), superAdmin = user("SUPER_ADMIN", "wecom"), reporter = user("CUSTOMER", "wechat");
        String project = project(manager), resource = id();
        publish("CREATED", project, resource, reporter, manager, reporter);
        assertEquals(1, pending(resource, manager, "WORK"));
        String first = jdbc.queryForObject("SELECT id FROM business_events WHERE resource_id=?", String.class, resource);
        assertEquals(1, count("notification_outbox", "event_id", first));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE business_events SET event_type='APPROVED' WHERE id=?", first));
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM business_events WHERE id=?", first));
        publish("SUBMITTED", project, resource, manager, manager, reporter);
        assertEquals(0, pending(resource, manager, "WORK"));
        assertEquals(1, pending(resource, admin, "REVIEW")); assertEquals(1, pending(resource, superAdmin, "REVIEW"));
        assertEquals(0, pending(resource, reporter, "REVIEW"));
        publish("REJECTED", project, resource, admin, manager, reporter);
        assertEquals(0, pending(resource, admin, "REVIEW")); assertEquals(1, pending(resource, manager, "WORK"));
        publish("SUBMITTED", project, resource, manager, manager, reporter);
        publish("APPROVED", project, resource, superAdmin, manager, reporter);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM work_todos WHERE resource_id=? AND status='PENDING'", Integer.class, resource));
        assertEquals(5, count("business_events", "resource_id", resource));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM notification_outbox o JOIN business_events e ON e.id=o.event_id WHERE e.resource_id=? AND o.status='SENT'", Integer.class, resource));
        // 外部微信发起人不伪装为内部企微接收者。
        assertEquals(0, count("notification_outbox", "recipient_user_id", reporter));
    }

    @Test void managerTransferBackReopensCorrectTodoWithoutChangingOldEventActors() {
        String first = user("PROJECT_MANAGER", "wecom"), second = user("PROJECT_MANAGER", "wecom"), admin = user("ADMIN", "wecom");
        String project = project(first), resource = id(); publish("CREATED", project, resource, admin, first, admin);
        Map<String, Object> there = transactions.execute(tx -> { lock(); return events.transfer(project, first, second, admin, "fixture forward"); });
        assertEquals(1, there.get("todoCount")); assertEquals(0, pending(resource, first, "WORK")); assertEquals(1, pending(resource, second, "WORK"));
        Map<String, Object> back = transactions.execute(tx -> { lock(); return events.transfer(project, second, first, admin, "fixture back"); });
        assertEquals(1, back.get("todoCount")); assertEquals(1, pending(resource, first, "WORK")); assertEquals(0, pending(resource, second, "WORK"));
        assertEquals(2, count("work_todos", "resource_id", resource));
        assertEquals(admin, jdbc.queryForObject("SELECT actor_user_id FROM business_events WHERE resource_id=? AND event_type='CREATED'", String.class, resource));
        assertTrue(((Number)there.get("canceledOutboxCount")).intValue() >= 1);
        assertFalse(((List<?>)there.get("todos")).isEmpty());
    }

    @Test void hiddenUploadRecordsHistoryButCreatesNoConstructionTodo() {
        String manager = user("PROJECT_MANAGER", "wecom"), worker = user("WORKER", "wecom"), project = project(manager), resource = id();
        transactions.executeWithoutResult(tx -> { lock(); events.publish("CREATED", project, "HIDDEN", resource, worker, manager, worker); });
        assertEquals(1, count("business_events", "resource_id", resource)); assertEquals(0, count("work_todos", "resource_id", resource));
    }
    @Test void deletedProjectCannotCreateEventsOrReopenTransferTodos() {
        String manager=user("PROJECT_MANAGER","wecom"),next=user("PROJECT_MANAGER","wecom"),project=project(manager),resource=id();
        jdbc.update("UPDATE projects SET deleted_at=CURRENT_TIMESTAMP(6) WHERE id=?",project);
        assertEquals(404,assertThrows(ApiException.class,()->publish("CREATED",project,resource,manager,manager,manager)).status());
        assertEquals(404,assertThrows(ApiException.class,()->transactions.execute(tx->{lock();return events.transfer(project,manager,next,manager,"deleted fixture");})).status());
        assertEquals(0,count("business_events","resource_id",resource));assertEquals(0,count("work_todos","resource_id",resource));
    }
    private void publish(String type, String project, String resource, String actor, String manager, String initiator) {
        transactions.executeWithoutResult(tx -> { lock(); events.publish(type, project, "RECTIFICATION", resource, actor, manager, initiator); });
    }
    private String user(String role, String provider) {
        assertEquals("nux_buildcare_test", jdbc.queryForObject("SELECT DATABASE()", String.class));
        String id = id(); jdbc.update("INSERT INTO p0_users(id,display_name,role,status,preferred_provider) VALUES (?,?,?,'ACTIVE',?)", id, "事件测试人员", role, provider);
        jdbc.update("INSERT INTO p0_user_identities(id,user_id,provider,tenant_key,external_id) VALUES (?,?,?,?,?)", id(), id, provider, "wecom".equals(provider) ? "test-corp" : "test-app", id()); return id;
    }
    private int pending(String resource, String user, String kind) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM work_todos WHERE resource_id=? AND assignee_user_id=? AND kind=? AND status='PENDING'", Integer.class, resource, user, kind);
    }
    private int count(String table, String key, String id) { return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + key + "=?", Integer.class, id); }
    private String project(String manager) {String id=id();jdbc.update("INSERT INTO projects(id,name,manager_id) VALUES (?,'事件隔离项目',?)",id,manager);return id;}
    private void lock() { jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE", Integer.class); }
    private static String id() { return UUID.randomUUID().toString(); }
}
