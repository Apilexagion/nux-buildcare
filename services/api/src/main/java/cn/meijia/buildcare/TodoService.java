package cn.meijia.buildcare;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 待办只是导航索引；每次读取重新按当前角色、项目和业务记录授权。 */
@Service
public final class TodoService {
    public record Todo(String id, String projectId, String projectName, String resourceType, String resourceId,
            String title, String kind, String status, long version, Instant createdAt, Instant updatedAt) {}
    private final JdbcTemplate jdbc;
    public TodoService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public PersonnelService.Page<Todo> list(AuthService.AuthContext context, String status, int page, int pageSize) {
        IdentityStore.User actor = current(context);
        if (!List.of("PENDING", "DONE", "ALL").contains(status) || page < 1 || page > 1_000_000 || pageSize < 1 || pageSize > 100)
            throw new ApiException(400, "TODO_QUERY_INVALID", "待办筛选或分页无效");
        List<Object> arguments = new ArrayList<>(); arguments.add(actor.id());
        String where = " WHERE t.assignee_user_id=? AND p.deleted_at IS NULL AND r.deleted_at IS NULL";
        if (!"ALL".equals(status)) { where += " AND t.status=?"; arguments.add(status); }
        if ("ADMIN".equals(actor.role())) {
            where += " AND (t.kind='WORK' OR t.kind='REVIEW' AND t.resource_type='RECTIFICATION')";
        } else if ("AFTERSALES_REVIEWER".equals(actor.role())) {
            where += " AND t.kind='REVIEW' AND t.resource_type='AFTERSALE' AND EXISTS (SELECT 1 FROM aftersale_submissions s WHERE s.aftersale_id=t.resource_id)";
        } else if (PersonnelRole.isProjectManager(actor.role())) {
            where += " AND t.kind='WORK' AND p.manager_id=? AND EXISTS (SELECT 1 FROM p0_users m WHERE m.id=p.manager_id AND m.role IN ('PROJECT_MANAGER','ENGINEERING_LEAD') AND m.status='ACTIVE' AND m.deleted_at IS NULL)";
            arguments.add(actor.id());
        } else if (Set.of("DESIGNER","WORKER","CUSTOMER").contains(actor.role())) {
            where += " AND t.kind='WORK' AND p.status<>'PAUSED' AND t.resource_type='RECTIFICATION' AND EXISTS (SELECT 1 FROM rectifications rr WHERE rr.id=t.resource_id AND rr.responsible_id=?)";
            arguments.add(actor.id());
        } else if (!"SUPER_ADMIN".equals(actor.role())) where += " AND 1=0";
        String from = " FROM work_todos t JOIN projects p ON p.id=t.project_id JOIN (SELECT id,project_id,title,deleted_at,'RECTIFICATION' AS resource_type FROM rectifications UNION ALL SELECT id,project_id,title,deleted_at,'AFTERSALE' AS resource_type FROM aftersales) r ON r.id=t.resource_id AND r.project_id=t.project_id AND r.resource_type=t.resource_type";
        long total = jdbc.queryForObject("SELECT COUNT(*)" + from + where, Long.class, arguments.toArray());
        arguments.add(pageSize); arguments.add((long)(page - 1) * pageSize);
        List<Todo> items = jdbc.query("SELECT t.*,p.name AS project_name,r.title" + from + where + " ORDER BY t.updated_at DESC,t.id LIMIT ? OFFSET ?",
                (rs, n) -> new Todo(rs.getString("id"), rs.getString("project_id"), rs.getString("project_name"), rs.getString("resource_type"), rs.getString("resource_id"), rs.getString("title"), rs.getString("kind"), rs.getString("status"), rs.getLong("version"), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant()), arguments.toArray());
        return new PersonnelService.Page<>(items, total, page, pageSize);
    }

    private IdentityStore.User current(AuthService.AuthContext context) {
        if (context == null || context.identity() == null || context.user() == null || context.identity().boundUserId() == null)
            throw new ApiException(403, "BOUND_IDENTITY_REQUIRED", "请先完成真实身份绑定");
        AuthService.SessionIdentity identity = context.identity();
        List<IdentityStore.User> rows = jdbc.query("SELECT u.id,u.display_name,u.role,u.status,u.permission_version FROM p0_users u JOIN p0_user_identities i ON i.user_id=u.id WHERE u.id=? AND u.deleted_at IS NULL AND i.provider=? AND i.tenant_key=? AND i.external_id=?",
                (rs, n) -> new IdentityStore.User(rs.getString("id"), rs.getString("display_name"), rs.getString("role"), rs.getString("status"), rs.getLong("permission_version")), identity.boundUserId(), identity.provider().id(), identity.tenant(), identity.externalId());
        if (rows.size() != 1 || !"ACTIVE".equals(rows.get(0).status()) || rows.get(0).permissionVersion() != identity.permissionVersion() || !rows.get(0).id().equals(context.user().id()))
            throw new ApiException(401, "PERMISSIONS_CHANGED", "身份或权限已更新，请重新登录");
        return rows.get(0);
    }
}
