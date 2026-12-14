package cn.meijia.buildcare;

import com.google.gson.Gson;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PersonnelService {
    public record Person(String id, String displayName, String phone, String role, String status,
            String preferredProvider, boolean bound, List<String> boundProviders, long version,
            int managedProjectCount, int memberProjectCount, Instant createdAt, Instant updatedAt) {}
    public record Page<T>(List<T> items, long total, int page, int pageSize) {}
    public record PersonInput(String displayName, String phone, String role, String preferredProvider,
            Long expectedVersion, Boolean confirmHighPrivilege) {}
    public record StatusInput(String status, Long expectedVersion) {}
    public record InviteInput(String provider, Integer expiresInMinutes) {}
    public record InviteInfo(String id, String provider, String status, Instant expiresAt, Instant createdAt) {}
    public record IssuedInvite(String id, String provider, String token, String verificationCode,
            Instant expiresAt, String deliveryInstruction) {
        @Override public String toString() { return "IssuedInvite[redacted]"; }
    }
    public record AuditEvent(long id, String action, String actorUserId, String targetUserId, String requestId,
            Map<?, ?> beforeSnapshot, Map<?, ?> afterSnapshot, Instant createdAt) {}
    private record Snapshot(String displayName, String role, String status, String preferredProvider, boolean deleted) {}
    private static final Gson JSON = new Gson();
    private static final String COLUMNS = "u.id,u.display_name,u.phone,u.role,u.status,u.preferred_provider,u.version,u.created_at,u.updated_at,"
            + "(SELECT GROUP_CONCAT(DISTINCT i.provider ORDER BY i.provider) FROM p0_user_identities i WHERE i.user_id=u.id) AS providers,"
            + "(SELECT COUNT(*) FROM projects p WHERE p.manager_id=u.id AND p.deleted_at IS NULL) AS managed_projects,"
            + "(SELECT COUNT(*) FROM project_members m JOIN projects p ON p.id=m.project_id WHERE m.user_id=u.id AND p.deleted_at IS NULL) AS member_projects";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final P0Settings settings;
    private final Clock clock;

    public PersonnelService(JdbcTemplate jdbc, TransactionTemplate transactions, P0Settings settings, Clock clock) {
        this.jdbc = jdbc; this.transactions = transactions; this.settings = settings; this.clock = clock;
    }

    public Page<Person> list(AuthService.AuthContext context, String q, String role, String status, int page, int pageSize) {
        requireManagement(context);
        pagination(page, pageSize);
        List<Object> arguments = new ArrayList<>();
        String where = " WHERE u.deleted_at IS NULL";
        if (q != null && !q.isBlank()) {
            if (q.length() > 100) throw invalid("搜索内容过长");
            where += " AND (u.display_name LIKE ? ESCAPE '!' OR u.phone LIKE ? ESCAPE '!')";
            String search = "%" + q.strip().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            arguments.add(search); arguments.add(search);
        }
        if (role != null && !role.isBlank()) { PersonnelRole.parse(role); where += " AND u.role=?"; arguments.add(role); }
        if (status != null && !status.isBlank()) { status(status); where += " AND u.status=?"; arguments.add(status); }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM p0_users u" + where, Long.class, arguments.toArray());
        arguments.add(pageSize); arguments.add((page - 1) * pageSize);
        List<Person> items = jdbc.query("SELECT " + COLUMNS + " FROM p0_users u" + where + " ORDER BY u.created_at DESC,u.id LIMIT ? OFFSET ?", this::person, arguments.toArray());
        return new Page<>(items, total, page, pageSize);
    }

    public Person get(AuthService.AuthContext context, String id) {
        requireManagement(context); return find(id, false);
    }

    public Person create(AuthService.AuthContext context, PersonInput input, String requestId) {
        if (input == null) throw invalid("请求内容不能为空");
        return mutate(context, actor -> {
            PersonnelRole role = PersonnelRole.parse(input.role());
            boolean actorSuper = "SUPER_ADMIN".equals(actor.role());
            if (role == PersonnelRole.SUPER_ADMIN || (role.privileged() && !actorSuper))
                throw new ApiException(403, "PRIVILEGED_CREATION_FORBIDDEN", role == PersonnelRole.SUPER_ADMIN
                    ? "超级管理员不能通过新增人员创建"
                    : "仅超级管理员可在新增人员时直接创建管理员");
            String name = name(input.displayName()), phone = phone(input.phone());
            String provider = provider(input.preferredProvider(), false);
            String id = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO p0_users(id,display_name,phone,role,status,preferred_provider) VALUES (?,?,?,?,'ACTIVE',?)", id, name, phone, role.name(), provider);
            Person created = find(id, false);
            audit("PERSON_CREATED", actor.id(), created.id(), null, snapshot(created, false), requestId);
            return created;
        });
    }

    public Person edit(AuthService.AuthContext context, String id, PersonInput input, String requestId) {
        if (input == null) throw invalid("请求内容不能为空");
        return mutate(context, actor -> {
            Person target = find(id, true);
            canManage(actor, target); version(target, input.expectedVersion());
            String name = name(input.displayName()), phone = phone(input.phone());
            PersonnelRole role = PersonnelRole.parse(input.role());
            String preferredProvider = provider(input.preferredProvider(), true);
            if (target.bound() && !Objects.equals(preferredProvider, target.preferredProvider()))
                throw new ApiException(409, "IDENTITY_PROVIDER_LOCKED", "已绑定人员不能直接修改身份来源");
            if (!target.bound() && preferredProvider == null) throw invalid("未绑定人员必须选择身份来源");
            if (!role.name().equals(target.role())) {
                if (actor.id().equals(target.id())) throw new ApiException(409, "SELF_ROLE_CHANGE_FORBIDDEN", "不能修改当前账号自身角色");
                managerGuard(target);
                if (!PersonnelRole.parse(actor.role()).mayManage(role)) throw forbidden();
                if (role.privileged()) {
                    if (!Boolean.TRUE.equals(input.confirmHighPrivilege()))
                        throw new ApiException(409, "PRIVILEGE_CONFIRMATION_REQUIRED", "授予管理权限前请再次确认");
                    if (!"ACTIVE".equals(target.status()) || !target.bound())
                        throw new ApiException(409, "BOUND_ACTIVE_USER_REQUIRED", "管理权限只能授予已启用且完成真实身份绑定的人员");
                    if (role == PersonnelRole.SUPER_ADMIN && jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=? AND provider='wecom' AND tenant_key=?", Integer.class, id, settings.tenant(Provider.WECOM)) == 0)
                        throw new ApiException(409, "WECOM_IDENTITY_REQUIRED", "超级管理员必须绑定本企业的真实企业微信身份");
                }
                if (role == PersonnelRole.AFTERSALES_REVIEWER && target.memberProjectCount() > 0)
                    throw new ApiException(409, "PROJECT_MEMBERSHIPS_PRESENT", "请先移除项目成员关系，再设置专职售后审核员");
                lastSuperAdminGuard(target);
            }
            jdbc.update("UPDATE p0_users SET display_name=?,phone=?,role=?,preferred_provider=? WHERE id=?", name, phone, role.name(), preferredProvider, id);
            if (!Objects.equals(preferredProvider, target.preferredProvider()) || !role.name().equals(target.role())) revokePending(id);
            Person updated = find(id, false);
            audit("PERSON_UPDATED", actor.id(), id, snapshot(target, false), snapshot(updated, false), requestId);
            return updated;
        });
    }

    public Person changeStatus(AuthService.AuthContext context, String id, StatusInput input, String requestId) {
        if (input == null) throw invalid("请求内容不能为空");
        return mutate(context, actor -> {
            Person target = find(id, true);
            canManage(actor, target); version(target, input.expectedVersion()); status(input.status());
            if (input.status().equals(target.status())) return target;
            if ("DISABLED".equals(input.status())) {
                if (actor.id().equals(id)) throw new ApiException(409, "SELF_DISABLE_FORBIDDEN", "不能停用当前账号");
                managerGuard(target); lastSuperAdminGuard(target); revokePending(id);
            }
            jdbc.update("UPDATE p0_users SET status=? WHERE id=?", input.status(), id);
            Person updated = find(id, false);
            audit("ACTIVE".equals(input.status()) ? "PERSON_ENABLED" : "PERSON_DISABLED", actor.id(), id, snapshot(target, false), snapshot(updated, false), requestId);
            return updated;
        });
    }

    public void delete(AuthService.AuthContext context, String id, long expectedVersion, boolean confirmed, String requestId) {
        mutate(context, actor -> {
            if (!"SUPER_ADMIN".equals(actor.role())) throw forbidden();
            Person target = find(id, true); version(target, expectedVersion);
            if (!confirmed) throw new ApiException(409, "DELETE_CONFIRMATION_REQUIRED", "删除人员前请再次确认");
            if (actor.id().equals(id)) throw new ApiException(409, "SELF_DELETE_FORBIDDEN", "不能删除当前账号");
            managerGuard(target); lastSuperAdminGuard(target);
            revokePending(id);
            jdbc.update("DELETE FROM project_members WHERE user_id=?", id);
            jdbc.update("UPDATE p0_users SET status='DISABLED',deleted_at=? WHERE id=?", Timestamp.from(clock.instant()), id);
            // 保留人员与真实身份，防止历史操作者丢失或原身份被另一人员重新占用。
            audit("PERSON_DELETED", actor.id(), id, snapshot(target, false), new Snapshot(target.displayName(), target.role(), "DISABLED", target.preferredProvider(), true), requestId);
            return null;
        });
    }

    public List<InviteInfo> invites(AuthService.AuthContext context, String id) {
        IdentityStore.User actor = requireManagement(context); Person target = find(id, false); canManage(actor, target);
        return jdbc.query("SELECT id,provider,verification_attempts,expires_at,consumed_at,revoked_at,created_at FROM p0_identity_invites WHERE target_user_id=? ORDER BY created_at DESC,id LIMIT 50", (rs, row) -> {
            Instant expires = rs.getTimestamp("expires_at").toInstant();
            String state = rs.getTimestamp("consumed_at") != null ? "CONSUMED" : rs.getTimestamp("revoked_at") != null ? "REVOKED"
                    : !expires.isAfter(clock.instant()) ? "EXPIRED" : rs.getInt("verification_attempts") >= 5 ? "LOCKED" : "PENDING";
            return new InviteInfo(rs.getString("id"), rs.getString("provider"), state, expires, rs.getTimestamp("created_at").toInstant());
        }, id);
    }

    public IssuedInvite issue(AuthService.AuthContext context, String id, InviteInput input, String requestId) {
        if (input == null) throw invalid("请求内容不能为空");
        return mutate(context, actor -> {
            Person target = find(id, true); canManage(actor, target);
            if (!"ACTIVE".equals(target.status()) || "SUPER_ADMIN".equals(target.role()))
                throw new ApiException(409, "INVITE_TARGET_UNAVAILABLE", "只能邀请已启用的非超级管理员人员");
            String provider = provider(input.provider(), false);
            int minutes = input.expiresInMinutes() == null ? 60 : input.expiresInMinutes();
            if (minutes < 5 || minutes > 1440) throw invalid("邀请有效期须为5至1440分钟");
            String tenant = settings.tenant(Provider.parse(provider));
            if (!P0Settings.present(tenant)) throw new ApiException(503, "PROVIDER_NOT_CONFIGURED", "该身份来源尚未配置");
            if (!target.bound() && !provider.equals(target.preferredProvider()))
                throw new ApiException(409, "INVITE_IDENTITY_MISMATCH", "首次绑定邀请必须匹配人员档案选择的身份来源");
            String token = Secrets.randomToken(), code = Secrets.randomVerificationCode(), inviteId = UUID.randomUUID().toString();
            Instant expires = clock.instant().plusSeconds(minutes * 60L);
            jdbc.update("UPDATE p0_identity_invites SET revoked_at=? WHERE target_user_id=? AND provider=? AND consumed_at IS NULL AND revoked_at IS NULL", Timestamp.from(clock.instant()), id, provider);
            jdbc.update("INSERT INTO p0_identity_invites(id,target_user_id,provider,tenant_key,token_hash,verification_hash,expires_at,issued_by) VALUES (?,?,?,?,?,?,?,?)", inviteId, id, provider, tenant, Secrets.hash(token), Secrets.hash(token + ":" + code), Timestamp.from(expires), actor.id());
            audit("INVITE_ISSUED", actor.id(), id, null, null, requestId);
            return new IssuedInvite(inviteId, provider, token, code, expires, "邀请令牌和八位核验码只显示本次；请通过两个独立渠道分别交付给本人，不要同时转发、写入日志或长期保存。");
        });
    }

    public void revoke(AuthService.AuthContext context, String inviteId, String requestId) {
        mutate(context, actor -> {
            identifier(inviteId);
            List<String> targets = jdbc.queryForList("SELECT target_user_id FROM p0_identity_invites WHERE id=?", String.class, inviteId);
            if (targets.isEmpty()) throw new ApiException(404, "INVITE_NOT_FOUND", "邀请不存在");
            Person target = find(targets.get(0), true); canManage(actor, target);
            int changed = jdbc.update("UPDATE p0_identity_invites SET revoked_at=? WHERE id=? AND consumed_at IS NULL AND revoked_at IS NULL", Timestamp.from(clock.instant()), inviteId);
            if (changed > 0) audit("INVITE_REVOKED", actor.id(), target.id(), null, null, requestId);
            return null;
        });
    }

    public Page<AuditEvent> auditEvents(AuthService.AuthContext context, int page, int pageSize) {
        IdentityStore.User actor = requireManagement(context);
        if (!"SUPER_ADMIN".equals(actor.role())) throw forbidden();
        pagination(page, pageSize);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM personnel_audit_events", Long.class);
        List<AuditEvent> events = jdbc.query("SELECT * FROM personnel_audit_events ORDER BY id DESC LIMIT ? OFFSET ?", (rs, row) -> new AuditEvent(rs.getLong("id"), rs.getString("action"), rs.getString("actor_user_id"), rs.getString("target_user_id"), rs.getString("request_id"), JSON.fromJson(rs.getString("before_snapshot"), Map.class), JSON.fromJson(rs.getString("after_snapshot"), Map.class), rs.getTimestamp("created_at").toInstant()), pageSize, (page - 1) * pageSize);
        return new Page<>(events, total, page, pageSize);
    }

    private <T> T mutate(AuthService.AuthContext context, Function<IdentityStore.User, T> operation) {
        requireManagement(context);
        return transactions.execute(transaction -> {
            jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE", Integer.class);
            List<IdentityStore.User> users = jdbc.query("SELECT id,display_name,role,status,permission_version FROM p0_users WHERE id=? AND deleted_at IS NULL FOR UPDATE", (rs, row) -> new IdentityStore.User(rs.getString("id"), rs.getString("display_name"), rs.getString("role"), rs.getString("status"), rs.getLong("permission_version")), context.user().id());
            if (users.isEmpty() || !"ACTIVE".equals(users.get(0).status())) throw new ApiException(401, "ACCOUNT_DISABLED", "账号已停用，请重新登录");
            IdentityStore.User actor = users.get(0);
            if (actor.permissionVersion() != context.identity().permissionVersion()) throw new ApiException(401, "PERMISSIONS_CHANGED", "权限已更新，请重新登录");
            if (!PersonnelRole.parse(actor.role()).management()) throw forbidden();
            Integer identities = jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=? AND provider=? AND tenant_key=? AND external_id=?", Integer.class, actor.id(), context.identity().provider().id(), context.identity().tenant(), context.identity().externalId());
            if (identities == 0) throw new ApiException(401, "IDENTITY_REVOKED", "身份绑定已变更，请重新登录");
            return operation.apply(actor);
        });
    }

    private IdentityStore.User requireManagement(AuthService.AuthContext context) {
        if (context == null || context.user() == null || context.identity().boundUserId() == null
                || !context.user().id().equals(context.identity().boundUserId()) || !"ACTIVE".equals(context.user().status())
                || !PersonnelRole.parse(context.user().role()).management()) throw forbidden();
        return context.user();
    }
    private void canManage(IdentityStore.User actor, Person target) {
        if (!PersonnelRole.parse(actor.role()).mayManage(PersonnelRole.parse(target.role()))) throw forbidden();
    }
    private Person find(String id, boolean lock) {
        identifier(id);
        List<Person> rows = jdbc.query("SELECT " + COLUMNS + " FROM p0_users u WHERE u.id=? AND u.deleted_at IS NULL" + (lock ? " FOR UPDATE" : ""), this::person, id);
        if (rows.isEmpty()) throw new ApiException(404, "PERSON_NOT_FOUND", "人员不存在或已删除");
        return rows.get(0);
    }
    private Person person(ResultSet rs, int row) throws SQLException {
        String providers = rs.getString("providers");
        List<String> boundProviders = providers == null ? List.of() : Arrays.asList(providers.split(","));
        return new Person(rs.getString("id"), rs.getString("display_name"), rs.getString("phone"), rs.getString("role"), rs.getString("status"), rs.getString("preferred_provider"), !boundProviders.isEmpty(), boundProviders, rs.getLong("version"), rs.getInt("managed_projects"), rs.getInt("member_projects"), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }
    private void managerGuard(Person target) {
        if (target.managedProjectCount() > 0) throw new ApiException(409, "MANAGER_HANDOVER_REQUIRED", "该人员仍担任项目经理，请先完成经理交接");
    }
    private void lastSuperAdminGuard(Person target) {
        if (!"SUPER_ADMIN".equals(target.role()) || !"ACTIVE".equals(target.status())) return;
        String tenant = settings.tenant(Provider.WECOM);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=? AND provider='wecom' AND tenant_key=?", Long.class, target.id(), tenant) == 0) return;
        long valid = jdbc.queryForObject("SELECT COUNT(*) FROM p0_users u WHERE u.role='SUPER_ADMIN' AND u.status='ACTIVE' AND u.deleted_at IS NULL AND EXISTS (SELECT 1 FROM p0_user_identities i WHERE i.user_id=u.id AND i.provider='wecom' AND i.tenant_key=?)", Long.class, tenant);
        if (valid <= 1) throw new ApiException(409, "LAST_SUPER_ADMIN", "必须保留至少一个已启用且绑定本企业微信身份的超级管理员");
    }
    private void revokePending(String id) {
        jdbc.update("UPDATE p0_identity_invites SET revoked_at=? WHERE target_user_id=? AND consumed_at IS NULL AND revoked_at IS NULL", Timestamp.from(clock.instant()), id);
    }
    private Snapshot snapshot(Person person, boolean deleted) { return new Snapshot(person.displayName(), person.role(), person.status(), person.preferredProvider(), deleted); }
    private void audit(String action, String actor, String target, Snapshot before, Snapshot after, String requestId) {
        jdbc.update("INSERT INTO personnel_audit_events(action,actor_user_id,target_user_id,request_id,before_snapshot,after_snapshot) VALUES (?,?,?,?,?,?)", action, actor, target, requestId, before == null ? null : JSON.toJson(before), after == null ? null : JSON.toJson(after));
    }
    private static void version(Person person, Long expected) {
        if (expected == null || expected < 1) throw invalid("请提供当前人员版本");
        if (person.version() != expected) throw new ApiException(409, "VERSION_CONFLICT", "人员资料已被更新，请刷新后重试");
    }
    private static void pagination(int page, int size) { if (page < 1 || page > 100000 || size < 1 || size > 100) throw invalid("分页范围无效"); }
    private static void identifier(String id) {
        if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw invalid("人员或邀请标识格式无效");
    }
    private static String name(String value) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > 50 || value.chars().anyMatch(Character::isISOControl)) throw invalid("姓名须为1至50个字符");
        return value.strip();
    }
    private static String phone(String value) {
        if (value == null || value.isBlank()) return null;
        if (value.length() > 32 || !value.matches("[0-9+() -]+")) throw invalid("电话格式无效，最多32个字符");
        return value.strip();
    }
    private static String provider(String value, boolean nullable) {
        if (value == null && nullable) return null;
        if (!"wecom".equals(value) && !"wechat".equals(value)) throw invalid("请选择企业微信或微信身份来源");
        return value;
    }
    private static void status(String value) { if (!"ACTIVE".equals(value) && !"DISABLED".equals(value)) throw invalid("人员状态无效"); }
    private static ApiException invalid(String message) { return new ApiException(400, "INVALID_REQUEST", message); }
    private static ApiException forbidden() { return new ApiException(403, "PERSONNEL_OPERATION_FORBIDDEN", "当前账号没有该人员操作权限"); }
}
