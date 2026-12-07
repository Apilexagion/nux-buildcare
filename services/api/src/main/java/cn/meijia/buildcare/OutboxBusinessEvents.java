package cn.meijia.buildcare;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 只负责事务持久化。外部发送由后续受控调度处理，不能影响已提交业务。 */
@Service
public final class OutboxBusinessEvents implements BusinessEvents {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final P0Settings settings;
    private static final Set<String> TYPES = Set.of("RECTIFICATION", "HIDDEN", "AFTERSALE");
    private static final Set<String> EVENTS = Set.of("CREATED", "SUBMITTED", "REJECTED", "APPROVED");

    public OutboxBusinessEvents(JdbcTemplate jdbc, Clock clock, P0Settings settings) {
        this.jdbc = jdbc; this.clock = clock; this.settings = settings;
    }

    @Override public void publish(String eventType, String projectId, String resourceType, String resourceId,
            String actorId, String responsibleId, String initiatorId) {
        transaction();
        if (!TYPES.contains(resourceType) || !EVENTS.contains(eventType)) throw new IllegalArgumentException("未知业务事件");
        liveProject(projectId);
        String eventId = event(eventType, projectId, resourceType, resourceId, actorId, responsibleId, initiatorId);
        Set<String> recipients = new LinkedHashSet<>();
        if (!"HIDDEN".equals(resourceType)) {
            complete(resourceType, resourceId);
            if ("CREATED".equals(eventType) || "REJECTED".equals(eventType)) {
                open(projectId, resourceType, resourceId, "WORK", responsibleId);
                recipients.add(responsibleId);
            } else if ("SUBMITTED".equals(eventType)) {
                String reviewer = "AFTERSALE".equals(resourceType) ? "AFTERSALES_REVIEWER" : "ADMIN";
                for (String user : jdbc.queryForList("SELECT u.id FROM p0_users u WHERE u.status='ACTIVE' AND u.deleted_at IS NULL AND u.role IN (?, 'SUPER_ADMIN') AND EXISTS (SELECT 1 FROM p0_user_identities i WHERE i.user_id=u.id)", String.class, reviewer)) {
                    open(projectId, resourceType, resourceId, "REVIEW", user); recipients.add(user);
                }
            } else {
                recipients.add(responsibleId); recipients.add(initiatorId);
            }
        } else {
            recipients.add(responsibleId);
        }
        for (String recipient : recipients) enqueue(eventId, recipient);
    }

    @Override public Map<String, Object> transfer(String projectId, String oldManagerId, String newManagerId,
            String actorId, String reason) {
        transaction();
        liveProject(projectId);
        // 全局安全锁由业务调用者先持有；逐条重开目标待办，支持历史经理来回交接而不撞唯一键。
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id,resource_type,resource_id,kind FROM work_todos WHERE project_id=? AND assignee_user_id=? AND status='PENDING' ORDER BY id FOR UPDATE", projectId, oldManagerId);
        List<Map<String, String>> moves = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String oldId = row.get("id").toString();
            jdbc.update("UPDATE work_todos SET status='DONE',version=version+1,completed_at=?,updated_at=? WHERE id=? AND status='PENDING'", now(), now(), oldId);
            String targetId = open(projectId, row.get("resource_type").toString(), row.get("resource_id").toString(), row.get("kind").toString(), newManagerId);
            moves.add(Map.of("oldTodoId", oldId, "newTodoId", targetId));
        }
        int canceled = jdbc.update("UPDATE notification_outbox o JOIN business_events e ON e.id=o.event_id SET o.status='CANCELED',o.updated_at=? WHERE e.project_id=? AND o.recipient_user_id=? AND o.status IN ('PENDING','FAILED','BLOCKED')", now(), projectId, oldManagerId);
        String eventId = event("MANAGER_TRANSFERRED", projectId, "PROJECT", projectId, actorId, newManagerId, oldManagerId);
        enqueue(eventId, newManagerId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("todoCount", moves.size()); result.put("todos", moves); result.put("canceledOutboxCount", canceled); result.put("eventId", eventId);
        return result;
    }

    private String event(String type, String project, String resourceType, String resource, String actor, String responsible, String initiator) {
        for (String value : List.of(project, resource, actor, responsible, initiator)) identifier(value);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO business_events(id,project_id,resource_type,resource_id,event_type,actor_user_id,responsible_user_id,initiator_user_id) VALUES (?,?,?,?,?,?,?,?)", id, project, resourceType, resource, type, actor, responsible, initiator);
        return id;
    }
    private void complete(String type, String id) {
        jdbc.update("UPDATE work_todos SET status='DONE',version=version+1,updated_at=?,completed_at=? WHERE resource_type=? AND resource_id=? AND status='PENDING'", now(), now(), type, id);
    }
    private String open(String project, String type, String resource, String kind, String user) {
        identifier(user);
        jdbc.update("INSERT INTO work_todos(id,project_id,resource_type,resource_id,kind,assignee_user_id) VALUES (?,?,?,?,?,?) ON DUPLICATE KEY UPDATE status='PENDING',version=version+1,updated_at=?,completed_at=NULL", UUID.randomUUID().toString(), project, type, resource, kind, user, now());
        return jdbc.queryForObject("SELECT id FROM work_todos WHERE resource_type=? AND resource_id=? AND kind=? AND assignee_user_id=?", String.class, type, resource, kind, user);
    }
    private void enqueue(String eventId, String user) {
        // 仅本企业真实企微身份；外部微信主动消息不冒充已支持。分发尚未启用，PENDING不是SENT。
        String tenant = settings.wecom() == null ? null : settings.wecom().corpId();
        if (!P0Settings.present(tenant)) return;
        // 与真实业务同事务捕获权限/身份以及业务版本；V11前的旧队列没有此证据，升级后不自动补发。
        jdbc.update("""
            INSERT IGNORE INTO notification_outbox(id,event_id,recipient_user_id,recipient_permission_version,recipient_identity_id,recipient_identity_hash,resource_version,resource_submission_id)
            SELECT ?,e.id,u.id,u.permission_version,i.id,SHA2(CONCAT(i.tenant_key,CHAR(31),i.external_id),256),
              CASE e.resource_type
                WHEN 'PROJECT' THEN (SELECT version FROM projects WHERE id=e.resource_id)
                WHEN 'RECTIFICATION' THEN (SELECT version FROM rectifications WHERE id=e.resource_id)
                WHEN 'AFTERSALE' THEN (SELECT version FROM aftersales WHERE id=e.resource_id)
                WHEN 'HIDDEN' THEN (SELECT version FROM hidden_records WHERE id=e.resource_id) END,
              CASE e.resource_type
                WHEN 'RECTIFICATION' THEN (SELECT latest_submission_id FROM rectifications WHERE id=e.resource_id)
                WHEN 'AFTERSALE' THEN (SELECT latest_submission_id FROM aftersales WHERE id=e.resource_id) END
            FROM p0_users u JOIN p0_user_identities i ON i.user_id=u.id AND i.provider='wecom' AND i.tenant_key=?
            JOIN business_events e ON e.id=? WHERE u.id=? AND u.status='ACTIVE' AND u.deleted_at IS NULL
            """,UUID.randomUUID().toString(),tenant,eventId,user);
    }
    private void liveProject(String projectId) {
        identifier(projectId);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM projects WHERE id=? AND deleted_at IS NULL", Integer.class, projectId) != 1)
            throw new ApiException(404, "PROJECT_NOT_FOUND", "项目不存在或已删除");
    }
    private Timestamp now() { return Timestamp.from(clock.instant()); }
    private static void identifier(String value) {
        if (value == null || !value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) throw new IllegalArgumentException("业务标识格式无效");
    }
    private static void transaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("事件必须与业务同事务记录");
    }
}
