package cn.meijia.buildcare;

import com.google.gson.Gson;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 项目基础授权；业务事项及待办尚未接入时明确披露交接范围，不返回伪统计。 */
@Service
public class ProjectService {
    public record ProjectInput(String name, String code, RegionCatalog.RegionInput region, String detailAddress,
            String projectDate, String clientOrg, String contactName, String contactPhone, String areaSquareMeters,
            String projectType, String note, String status, String managerId, Long expectedVersion) {}
    public record StatusInput(String status, Long expectedVersion) {}
    public record TransferInput(String managerId, String reason, Long expectedVersion) {}
    public record MembersInput(List<String> userIds, Long expectedVersion) {}
    public record InviteInput(String provider, Integer expiresInMinutes, Long expectedVersion) {}
    public record RevokeInput(Long expectedVersion) {}
    public record ExternalInput(String displayName, String phone, String role, String preferredProvider,
            Long expectedVersion, Integer expiresInMinutes) {}
    public record Capabilities(boolean editBase, boolean changeStatus, boolean transferManager,
            boolean manageMembers, boolean viewContacts, boolean canCreateRectification, boolean canUploadHidden,
            boolean canCreateAftersale) {}
    public record Candidate(String id, String displayName, String role, boolean bound) {}
    public record Member(String id, String displayName, String role, String status, boolean bound,
            List<String> boundProviders, String preferredProvider, boolean currentManager) {}
    public record Members(List<Member> items, long version) {}
    public record ExternalMember(Member member, long version, PersonnelService.IssuedInvite invitation) {}
    public record AuditEvent(long id, String projectId, String action, String actorUserId, String requestId,
            Map<?, ?> beforeSnapshot, Map<?, ?> afterSnapshot, Instant createdAt) {}
    private record Row(String id, String name, String code, String managerId, String managerName, String status,
            RegionCatalog.RegionSnapshot region, String detailAddress, LocalDate projectDate, String clientOrg,
            String contactName, String contactPhone, BigDecimal areaSquareMeters, String projectType, String note, long version) {}
    private record Base(String name, String code, RegionCatalog.RegionSnapshot region, String detailAddress,
            LocalDate projectDate, String clientOrg, String contactName, String contactPhone,
            BigDecimal areaSquareMeters, String projectType, String note) {}
    private static final Gson JSON = new Gson();
    private static final Set<String> STATUSES = Set.of("PREPARING", "IN_PROGRESS", "COMPLETED", "PAUSED");
    private static final Set<String> MEMBER_ROLES = Set.of("DESIGNER", "WORKER", "CUSTOMER");
    private static final String SELECT = "SELECT p.*,u.display_name AS manager_name FROM projects p JOIN p0_users u ON u.id=p.manager_id";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final RegionCatalog regions;
    private final P0Settings settings;
    private final Clock clock;
    private final BusinessEvents businessEvents;

    public ProjectService(JdbcTemplate jdbc, TransactionTemplate transactions, RegionCatalog regions,
            P0Settings settings, Clock clock, BusinessEvents businessEvents) {
        this.jdbc = jdbc; this.transactions = transactions; this.regions = regions; this.settings = settings; this.clock = clock; this.businessEvents = businessEvents;
    }

    public PersonnelService.Page<Map<String, Object>> list(AuthService.AuthContext context, String q, String status, int page, int pageSize) {
        IdentityStore.User actor = bound(context); pagination(page, pageSize);
        List<Object> args = new ArrayList<>();
        String where = " WHERE p.deleted_at IS NULL";
        if (!management(actor)) {
            if (PersonnelRole.isProjectManager(actor.role())) where += " AND p.manager_id=?";
            else if (MEMBER_ROLES.contains(actor.role())) where += " AND EXISTS (SELECT 1 FROM project_members m WHERE m.project_id=p.id AND m.user_id=?)";
            else throw forbidden();
            args.add(actor.id());
        }
        if (status != null && !status.isBlank()) { projectStatus(status); where += " AND p.status=?"; args.add(status); }
        if (q != null && !q.isBlank()) {
            String query = search(q);
            where += " AND (p.name LIKE ? ESCAPE '!' OR p.code LIKE ? ESCAPE '!' OR p.project_type LIKE ? ESCAPE '!')";
            args.add(query); args.add(query); args.add(query);
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM projects p" + where, Long.class, args.toArray());
        args.add(pageSize); args.add((page - 1) * pageSize);
        // Release the page query connection before statistics/capability lookups borrow another one.
        List<Row> rows = jdbc.query(SELECT + where + " ORDER BY p.created_at DESC,p.id LIMIT ? OFFSET ?", this::row, args.toArray());
        List<Map<String, Object>> items = new ArrayList<>();
        for (Row project : rows) items.add(summary(project, actor));
        return new PersonnelService.Page<>(items, total, page, pageSize);
    }

    public Map<String, Object> get(AuthService.AuthContext context, String id) {
        IdentityStore.User actor = bound(context); Row project = find(id, false); access(actor, project);
        return detail(project, actor);
    }

    public Map<String, Object> create(AuthService.AuthContext context, ProjectInput input, String requestId) {
        if (input == null) throw invalid("请求内容不能为空");
        return mutate(context, actor -> {
            requireManagement(actor);
            String managerId = input.managerId(); validManager(managerId);
            String status = input.status() == null ? "PREPARING" : input.status(); projectStatus(status);
            String code = input.code() == null || input.code().isBlank() ? "GC-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20).toUpperCase(java.util.Locale.ROOT) : field(input.code(), 40, true, false);
            Base base = base(input, code, null);
            String id = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO projects(id,name,code,manager_id,status,region_snapshot,detail_address,project_date,client_org,contact_name,contact_phone,area_square_meters,project_type,note) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id, base.name(), code, managerId, status, JSON.toJson(base.region()), base.detailAddress(), java.sql.Date.valueOf(base.projectDate()),
                    base.clientOrg(), base.contactName(), base.contactPhone(), base.areaSquareMeters(), base.projectType(), base.note());
            jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)", id, managerId);
            Row created = find(id, false); audit(id, actor.id(), "PROJECT_CREATED", null, snapshot(created), requestId);
            return detail(created, actor);
        });
    }

    public Map<String, Object> edit(AuthService.AuthContext context, String id, ProjectInput input, String requestId) {
        if (input == null) throw invalid("请求内容不能为空");
        return mutate(context, actor -> {
            if (!"SUPER_ADMIN".equals(actor.role())) throw forbidden();
            Row target = find(id, true); version(target, input.expectedVersion());
            if (input.managerId() != null && !input.managerId().equals(target.managerId())) throw conflict("MANAGER_TRANSFER_REQUIRED", "项目经理须通过交接操作变更");
            if (input.status() != null && !input.status().equals(target.status())) throw conflict("PROJECT_STATUS_ROUTE_REQUIRED", "项目状态须通过状态操作变更");
            String code = input.code() == null ? target.code() : field(input.code(), 40, true, false);
            if (code == null) throw invalid("请填写项目编号");
            Base base = base(input, code, target.region());
            jdbc.update("UPDATE projects SET name=?,code=?,region_snapshot=?,detail_address=?,project_date=?,client_org=?,contact_name=?,contact_phone=?,area_square_meters=?,project_type=?,note=? WHERE id=?",
                    base.name(), code, JSON.toJson(base.region()), base.detailAddress(), java.sql.Date.valueOf(base.projectDate()), base.clientOrg(), base.contactName(), base.contactPhone(), base.areaSquareMeters(), base.projectType(), base.note(), id);
            Row changed = find(id, false); audit(id, actor.id(), "PROJECT_UPDATED", snapshot(target), snapshot(changed), requestId);
            return detail(changed, actor);
        });
    }

    public Map<String, Object> status(AuthService.AuthContext context, String id, StatusInput input, String requestId) {
        if (input == null) throw invalid("请求内容不能为空");
        return mutate(context, actor -> {
            requireManagement(actor); Row target = find(id, true); version(target, input.expectedVersion()); projectStatus(input.status());
            if (target.status().equals(input.status())) return detail(target, actor);
            jdbc.update("UPDATE projects SET status=? WHERE id=?", input.status(), id);
            Row changed = find(id, false); audit(id, actor.id(), "PROJECT_STATUS_CHANGED", snapshot(target), snapshot(changed), requestId);
            return detail(changed, actor);
        });
    }

    public Map<String, Object> transfer(AuthService.AuthContext context, String id, TransferInput input, String requestId) {
        if (input == null) throw invalid("请求内容不能为空");
        return mutate(context, actor -> {
            requireManagement(actor); Row target = find(id, true); version(target, input.expectedVersion());
            String reason = field(input.reason(), 500, true, true); validManager(input.managerId());
            if (target.managerId().equals(input.managerId())) throw conflict("MANAGER_UNCHANGED", "请选择不同的项目经理");
            jdbc.update("UPDATE projects SET manager_id=? WHERE id=?", input.managerId(), id);
            jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?", id, target.managerId());
            jdbc.update("INSERT IGNORE INTO project_members(project_id,user_id) VALUES (?,?)", id, input.managerId());
            int revoked = jdbc.update("UPDATE p0_identity_invites SET revoked_at=? WHERE project_id=? AND issued_by=? AND consumed_at IS NULL AND revoked_at IS NULL", Timestamp.from(clock.instant()), id, target.managerId());
            Row changed = find(id, false);
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("managerId", changed.managerId()); manifest.put("reason", reason);
            List<String> rectificationIds = jdbc.queryForList("SELECT id FROM rectifications WHERE project_id=? AND deleted_at IS NULL AND status<>'CLOSED' AND responsible_id=? ORDER BY id FOR UPDATE", String.class, id, target.managerId());
            int moved = jdbc.update("UPDATE rectifications SET responsible_id=?,updated_at=? WHERE project_id=? AND deleted_at IS NULL AND status<>'CLOSED' AND responsible_id=?", input.managerId(), Timestamp.from(clock.instant()), id, target.managerId());
            List<String> aftersaleIds = jdbc.queryForList("SELECT id FROM aftersales WHERE project_id=? AND deleted_at IS NULL AND status<>'CLOSED' ORDER BY id FOR UPDATE", String.class, id);
            int aftersaleMoved = jdbc.update("UPDATE aftersales SET responsible_id=?,updated_at=? WHERE project_id=? AND deleted_at IS NULL AND status<>'CLOSED'", input.managerId(), Timestamp.from(clock.instant()), id);
            Map<String, Object> todos = businessEvents.transfer(id, target.managerId(), input.managerId(), actor.id(), reason);
            manifest.put("scope", "PROJECT_ACCESS_RECTIFICATIONS_AFTERSALES_AND_TODOS"); manifest.put("businessItemsIntegrated", true);
            manifest.put("rectificationIds", rectificationIds); manifest.put("rectificationCount", moved); manifest.put("todoTransfer", todos);
            manifest.put("aftersaleIds", aftersaleIds); manifest.put("aftersaleCount", aftersaleMoved); manifest.put("pendingModules", List.of());
            manifest.put("revokedProjectInvites", revoked);
            audit(id, actor.id(), "PROJECT_MANAGER_TRANSFERRED", Map.of("managerId", target.managerId()), manifest, requestId);
            return detail(changed, actor);
        });
    }

    public Members members(AuthService.AuthContext context, String id) {
        IdentityStore.User actor = bound(context); Row project = find(id, false); access(actor, project);
        return members(project);
    }

    public PersonnelService.Page<Candidate> managerCandidates(AuthService.AuthContext context, String q, int page, int pageSize) {
        IdentityStore.User actor = bound(context); requireManagement(actor);
        return candidates("u.role IN ('PROJECT_MANAGER','ENGINEERING_LEAD') AND EXISTS (SELECT 1 FROM p0_user_identities i WHERE i.user_id=u.id)", new ArrayList<>(), q, page, pageSize);
    }

    public PersonnelService.Page<Candidate> memberCandidates(AuthService.AuthContext context, String id, String q, int page, int pageSize) {
        IdentityStore.User actor = bound(context); Row project = find(id, false); requireMemberManagement(actor, project);
        return candidates("u.role IN ('DESIGNER','WORKER','CUSTOMER') AND u.id<>? AND NOT EXISTS (SELECT 1 FROM project_members m WHERE m.project_id=? AND m.user_id=u.id)", new ArrayList<>(List.of(project.managerId(), id)), q, page, pageSize);
    }

    public Members addMembers(AuthService.AuthContext context, String id, MembersInput input, String requestId) {
        if (input == null || input.userIds() == null || input.userIds().isEmpty() || input.userIds().size() > 100 || new HashSet<>(input.userIds()).size() != input.userIds().size()) throw invalid("请选择1至100名不重复人员");
        return mutate(context, actor -> {
            Row project = find(id, true); requireMemberManagement(actor, project); version(project, input.expectedVersion());
            for (String userId : input.userIds()) {
                Member candidate = person(userId, project.managerId(), true);
                if (!"ACTIVE".equals(candidate.status()) || !MEMBER_ROLES.contains(candidate.role())) throw conflict("MEMBER_NOT_ELIGIBLE", "所选人员已停用或不属于可添加的业务角色");
                if (isMember(id, userId)) throw conflict("MEMBER_ALREADY_PRESENT", "所选人员已加入项目，请刷新后重试");
                jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)", id, userId);
                audit(id, actor.id(), "PROJECT_MEMBER_ADDED", null, candidate, requestId);
            }
            touch(id); return members(find(id, false));
        });
    }

    public Members removeMember(AuthService.AuthContext context, String id, String userId, long expectedVersion, boolean confirm, String requestId) {
        return mutate(context, actor -> {
            Row project = find(id, true); requireMemberManagement(actor, project); version(project, expectedVersion); identifier(userId);
            if (!confirm) throw conflict("MEMBER_REMOVAL_CONFIRMATION_REQUIRED", "移除人员前请再次确认");
            if (project.managerId().equals(userId)) throw conflict("MANAGER_TRANSFER_REQUIRED", "当前项目经理须先交接，不能直接移除");
            if (!isMember(id, userId)) throw new ApiException(404, "PROJECT_MEMBER_NOT_FOUND", "该人员不在项目中");
            Member before = person(userId, project.managerId(), true);
            int revoked = jdbc.update("UPDATE p0_identity_invites SET revoked_at=? WHERE project_id=? AND target_user_id=? AND consumed_at IS NULL AND revoked_at IS NULL", Timestamp.from(clock.instant()), id, userId);
            jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?", id, userId);
            touch(id); audit(id, actor.id(), "PROJECT_MEMBER_REMOVED", before, null, requestId);
            if (revoked > 0) audit(id, actor.id(), "PROJECT_MEMBER_INVITES_REVOKED", null, Map.of("targetUserId", userId, "revokedCount", revoked), requestId);
            return members(find(id, false));
        });
    }

    public ExternalMember externalMember(AuthService.AuthContext context, String id, ExternalInput input, String requestId) {
        if (input == null) throw invalid("请求内容不能为空");
        return mutate(context, actor -> {
            Row project = find(id, true); requireMemberManagement(actor, project); version(project, input.expectedVersion());
            if (input.role() == null) throw invalid("请选择项目成员角色");
            if (!MEMBER_ROLES.contains(input.role())) throw forbidden();
            String name = field(input.displayName(), 50, true, false), phone = phone(input.phone(), 32), provider = provider(input.preferredProvider());
            String userId = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO p0_users(id,display_name,phone,role,status,preferred_provider) VALUES (?,?,?,?,'ACTIVE',?)", userId, name, phone, input.role(), provider);
            jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)", id, userId);
            PersonnelService.IssuedInvite invitation = issueLocked(actor, project, userId, provider, input.expiresInMinutes(), requestId);
            Member member = person(userId, project.managerId(), false);
            touch(id); audit(id, actor.id(), "PROJECT_EXTERNAL_MEMBER_CREATED", null, member, requestId);
            jdbc.update("INSERT INTO personnel_audit_events(action,actor_user_id,target_user_id,request_id,after_snapshot) VALUES ('PERSON_CREATED',?,?,?,?)", actor.id(), userId, requestId, JSON.toJson(Map.of("displayName", name, "role", input.role(), "status", "ACTIVE", "preferredProvider", provider, "deleted", false)));
            return new ExternalMember(member, find(id, false).version(), invitation);
        });
    }

    public List<PersonnelService.InviteInfo> invites(AuthService.AuthContext context, String id, String userId) {
        IdentityStore.User actor = bound(context); Row project = find(id, false); requireMemberManagement(actor, project); invitationTarget(project, userId, false);
        return jdbc.query("SELECT id,provider,verification_attempts,expires_at,consumed_at,revoked_at,created_at FROM p0_identity_invites WHERE project_id=? AND target_user_id=? ORDER BY created_at DESC,id LIMIT 50", (rs, n) -> {
            Instant expires = rs.getTimestamp("expires_at").toInstant();
            String state = rs.getTimestamp("consumed_at") != null ? "CONSUMED" : rs.getTimestamp("revoked_at") != null ? "REVOKED" : !expires.isAfter(clock.instant()) ? "EXPIRED" : rs.getInt("verification_attempts") >= 5 ? "LOCKED" : "PENDING";
            return new PersonnelService.InviteInfo(rs.getString("id"), rs.getString("provider"), state, expires, rs.getTimestamp("created_at").toInstant());
        }, id, userId);
    }

    public PersonnelService.IssuedInvite issue(AuthService.AuthContext context, String id, String userId, InviteInput input, String requestId) {
        if (input == null) throw invalid("请求内容不能为空");
        return mutate(context, actor -> {
            Row project = find(id, true); requireMemberManagement(actor, project); version(project, input.expectedVersion());
            return issueLocked(actor, project, userId, input.provider(), input.expiresInMinutes(), requestId);
        });
    }

    public void revoke(AuthService.AuthContext context, String id, String inviteId, RevokeInput input, String requestId) {
        if (input == null) throw invalid("请求内容不能为空");
        mutate(context, actor -> {
            Row project = find(id, true); requireMemberManagement(actor, project); version(project, input.expectedVersion()); identifier(inviteId);
            List<String> targets = jdbc.queryForList("SELECT target_user_id FROM p0_identity_invites WHERE id=? AND project_id=? FOR UPDATE", String.class, inviteId, id);
            if (targets.isEmpty()) throw new ApiException(404, "INVITE_NOT_FOUND", "邀请不属于本项目或不存在");
            invitationTarget(project, targets.get(0), true);
            int changed = jdbc.update("UPDATE p0_identity_invites SET revoked_at=? WHERE id=? AND consumed_at IS NULL AND revoked_at IS NULL", Timestamp.from(clock.instant()), inviteId);
            if (changed > 0) audit(id, actor.id(), "PROJECT_INVITE_REVOKED", null, Map.of("inviteId", inviteId, "targetUserId", targets.get(0)), requestId);
            return null;
        });
    }

    public PersonnelService.Page<AuditEvent> auditEvents(AuthService.AuthContext context, String projectId, int page, int pageSize) {
        IdentityStore.User actor = bound(context); requireManagement(actor); pagination(page, pageSize);
        List<Object> args = new ArrayList<>(); String where = " WHERE EXISTS (SELECT 1 FROM projects p WHERE p.id=project_audit_events.project_id AND p.deleted_at IS NULL)";
        if (projectId != null) { find(projectId, false); where += " AND project_id=?"; args.add(projectId); }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM project_audit_events" + where, Long.class, args.toArray());
        args.add(pageSize); args.add((page - 1) * pageSize);
        List<AuditEvent> events = jdbc.query("SELECT * FROM project_audit_events" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", (rs, n) -> new AuditEvent(rs.getLong("id"), rs.getString("project_id"), rs.getString("action"), rs.getString("actor_user_id"), rs.getString("request_id"), JSON.fromJson(rs.getString("before_snapshot"), Map.class), JSON.fromJson(rs.getString("after_snapshot"), Map.class), rs.getTimestamp("created_at").toInstant()), args.toArray());
        return new PersonnelService.Page<>(events, total, page, pageSize);
    }

    private PersonnelService.IssuedInvite issueLocked(IdentityStore.User actor, Row project, String userId, String source, Integer expiry, String requestId) {
        Member target = invitationTarget(project, userId, true); String provider = provider(source);
        List<String> projectGrants = jdbc.queryForList("SELECT m.project_id FROM project_members m JOIN projects p ON p.id=m.project_id WHERE m.user_id=? AND p.deleted_at IS NULL UNION SELECT id FROM projects WHERE manager_id=? AND deleted_at IS NULL", String.class, userId, userId);
        if (target.bound() || projectGrants.size() != 1 || !project.id().equals(projectGrants.get(0)))
            throw conflict("PROJECT_INVITE_REQUIRES_GLOBAL_MANAGEMENT", "项目邀请仅限本项目唯一授权且未绑定的人员；已有身份或跨项目人员请由人员管理员核验邀请");
        if (!provider.equals(target.preferredProvider())) throw conflict("INVITE_IDENTITY_MISMATCH", "首次绑定必须匹配人员档案身份来源");
        int minutes = expiry == null ? 60 : expiry;
        if (minutes < 5 || minutes > 1440) throw invalid("邀请有效期须为5至1440分钟");
        String tenant = "wecom".equals(provider) ? settings.wecom() == null ? null : settings.wecom().corpId() : settings.wechat() == null ? null : settings.wechat().appId();
        if (!P0Settings.present(tenant)) throw new ApiException(503, "PROVIDER_NOT_CONFIGURED", "该身份来源尚未配置");
        String code = InviteService.uniqueCode(jdbc), inviteId = UUID.randomUUID().toString();
        Instant expires = clock.instant().plusSeconds(minutes * 60L);
        jdbc.update("UPDATE p0_identity_invites SET revoked_at=? WHERE project_id=? AND target_user_id=? AND provider=? AND consumed_at IS NULL AND revoked_at IS NULL", Timestamp.from(clock.instant()), project.id(), userId, provider);
        jdbc.update("INSERT INTO p0_identity_invites(id,target_user_id,provider,tenant_key,token_hash,verification_hash,expires_at,issued_by,project_id) VALUES (?,?,?,?,?,?,?,?,?)", inviteId, userId, provider, tenant, Secrets.hash(code), Secrets.hash(code), Timestamp.from(expires), actor.id(), project.id());
        audit(project.id(), actor.id(), "PROJECT_INVITE_ISSUED", null, Map.of("inviteId", inviteId, "targetUserId", userId, "provider", provider, "expiresAt", expires.toString()), requestId);
        return new PersonnelService.IssuedInvite(inviteId, provider, code, expires, "六位邀请码仅显示本次；请通过单独渠道交付本人，不要转发、写入日志或长期保存。");
    }

    private Member invitationTarget(Row project, String userId, boolean lock) {
        identifier(userId);
        if (!isMember(project.id(), userId)) throw new ApiException(404, "PROJECT_MEMBER_NOT_FOUND", "该人员不在本项目中");
        Member target = person(userId, project.managerId(), lock);
        if (!"ACTIVE".equals(target.status()) || !MEMBER_ROLES.contains(target.role())) throw conflict("INVITE_TARGET_UNAVAILABLE", "只能邀请本项目已启用的设计师、工人或客户");
        return target;
    }

    private PersonnelService.Page<Candidate> candidates(String condition, List<Object> args, String q, int page, int pageSize) {
        pagination(page, pageSize);
        String where = " WHERE u.deleted_at IS NULL AND u.status='ACTIVE' AND " + condition;
        if (q != null && !q.isBlank()) {
            String query = search(q);
            where += " AND (u.display_name LIKE ? ESCAPE '!' OR u.phone LIKE ? ESCAPE '!' OR u.role LIKE ? ESCAPE '!' OR CASE u.role WHEN 'PROJECT_MANAGER' THEN '项目经理' WHEN 'ENGINEERING_LEAD' THEN '工程部负责人' WHEN 'DESIGNER' THEN '设计师' WHEN 'WORKER' THEN '工人' WHEN 'CUSTOMER' THEN '客户' END LIKE ? ESCAPE '!')";
            args.add(query); args.add(query); args.add(query); args.add(query);
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM p0_users u" + where, Long.class, args.toArray());
        args.add(pageSize); args.add((page - 1) * pageSize);
        List<Candidate> items = jdbc.query("SELECT u.id,u.display_name,u.role,EXISTS (SELECT 1 FROM p0_user_identities i WHERE i.user_id=u.id) AS bound FROM p0_users u" + where + " ORDER BY u.display_name,u.id LIMIT ? OFFSET ?", (rs, n) -> new Candidate(rs.getString("id"), rs.getString("display_name"), rs.getString("role"), rs.getBoolean("bound")), args.toArray());
        return new PersonnelService.Page<>(items, total, page, pageSize);
    }

    private Members members(Row project) {
        List<Member> items = jdbc.query("SELECT u.*,(SELECT GROUP_CONCAT(DISTINCT provider ORDER BY provider) FROM p0_user_identities i WHERE i.user_id=u.id) AS providers FROM p0_users u WHERE u.deleted_at IS NULL AND (u.id=? OR EXISTS (SELECT 1 FROM project_members m WHERE m.project_id=? AND m.user_id=u.id)) ORDER BY (u.id=?) DESC,u.created_at,u.id", (rs, n) -> member(rs, project.managerId()), project.managerId(), project.id(), project.managerId());
        return new Members(items, project.version());
    }
    private Member person(String id, String managerId, boolean lock) {
        identifier(id);
        List<Member> rows = jdbc.query("SELECT u.*,(SELECT GROUP_CONCAT(DISTINCT provider ORDER BY provider) FROM p0_user_identities i WHERE i.user_id=u.id) AS providers FROM p0_users u WHERE u.id=? AND u.deleted_at IS NULL" + (lock ? " FOR UPDATE" : ""), (rs, n) -> member(rs, managerId), id);
        if (rows.isEmpty()) throw new ApiException(404, "PERSON_NOT_FOUND", "人员不存在或已删除");
        return rows.get(0);
    }
    private Member member(ResultSet rs, String managerId) throws SQLException {
        String providers = rs.getString("providers"); List<String> sources = providers == null ? List.of() : Arrays.asList(providers.split(","));
        return new Member(rs.getString("id"), rs.getString("display_name"), rs.getString("role"), rs.getString("status"), !sources.isEmpty(), sources, rs.getString("preferred_provider"), managerId.equals(rs.getString("id")));
    }
    private boolean isMember(String projectId, String userId) { return jdbc.queryForObject("SELECT COUNT(*) FROM project_members WHERE project_id=? AND user_id=?", Integer.class, projectId, userId) > 0; }
    private void touch(String id) { jdbc.update("UPDATE projects SET version=version WHERE id=?", id); }
    private void validManager(String id) {
        Member person = person(id, "", true);
        if (!PersonnelRole.isProjectManager(person.role()) || !"ACTIVE".equals(person.status()) || !person.bound()) throw conflict("PROJECT_MANAGER_NOT_ELIGIBLE", "项目经理或工程部负责人须为已启用且真实绑定的人员");
    }

    private Base base(ProjectInput input, String code, RegionCatalog.RegionSnapshot existing) {
        RegionCatalog.RegionSnapshot region = input.region() == null ? existing : regions.normalize(input.region());
        if (region == null) throw invalid("请选择完整项目地区");
        LocalDate date;
        try { date = LocalDate.parse(input.projectDate() == null ? "" : input.projectDate()); }
        catch (DateTimeParseException exception) { throw invalid("请填写有效立项日期"); }
        if (date.getYear() < 1000 || date.getYear() > 9999) throw invalid("立项日期超出范围");
        BigDecimal area = null;
        if (input.areaSquareMeters() != null && !input.areaSquareMeters().isBlank()) {
            if (!input.areaSquareMeters().matches("(?:0|[1-9][0-9]{0,11})(?:\\.[0-9]{1,2})?")) throw invalid("建筑面积须为非负数，最多两位小数");
            area = new BigDecimal(input.areaSquareMeters());
        }
        return new Base(field(input.name(), 100, true, false), code, region, field(input.detailAddress(), 300, true, true), date,
                field(input.clientOrg(), 100, false, false), field(input.contactName(), 80, false, false), phone(input.contactPhone(), 40), area,
                field(input.projectType(), 80, false, false), field(input.note(), 500, false, true));
    }
    private Row find(String id, boolean lock) {
        identifier(id); List<Row> rows = jdbc.query(SELECT + " WHERE p.id=? AND p.deleted_at IS NULL" + (lock ? " FOR UPDATE" : ""), this::row, id);
        if (rows.isEmpty()) throw new ApiException(404, "PROJECT_NOT_FOUND", "项目不存在");
        return rows.get(0);
    }
    private Row row(ResultSet rs, int n) throws SQLException {
        java.sql.Date date = rs.getDate("project_date");
        return new Row(rs.getString("id"), rs.getString("name"), rs.getString("code"), rs.getString("manager_id"), rs.getString("manager_name"), rs.getString("status"), JSON.fromJson(rs.getString("region_snapshot"), RegionCatalog.RegionSnapshot.class), rs.getString("detail_address"), date == null ? null : date.toLocalDate(), rs.getString("client_org"), rs.getString("contact_name"), rs.getString("contact_phone"), rs.getBigDecimal("area_square_meters"), rs.getString("project_type"), rs.getString("note"), rs.getLong("version"));
    }
    private Capabilities capabilities(Row project, IdentityStore.User actor) { boolean manage = management(actor), current = project.managerId().equals(actor.id()); return new Capabilities("SUPER_ADMIN".equals(actor.role()), manage, manage, manage || current, manage || current, true, manage || current || "WORKER".equals(actor.role()), true); }
    private Map<String, Object> summary(Row row, IdentityStore.User actor) {
        Map<String, Object> result = new LinkedHashMap<>(); result.put("id", row.id()); result.put("name", row.name()); result.put("code", row.code());
        result.put("status", row.status()); result.put("managerId", row.managerId()); result.put("managerName", row.managerName());
        optional(result, "projectType", row.projectType()); result.put("version", row.version()); result.put("capabilities", capabilities(row, actor)); result.put("statistics", statistics(row.id())); return result;
    }
    private Map<String, Object> detail(Row row, IdentityStore.User actor) {
        Map<String, Object> result = summary(row, actor); result.put("region", row.region()); result.put("detailAddress", row.detailAddress());
        result.put("projectDate", row.projectDate() == null ? null : row.projectDate().toString()); optional(result, "clientOrg", row.clientOrg());
        if (capabilities(row, actor).viewContacts()) { optional(result, "contactName", row.contactName()); optional(result, "contactPhone", row.contactPhone()); }
        optional(result, "areaSquareMeters", row.areaSquareMeters() == null ? null : row.areaSquareMeters().toPlainString()); optional(result, "note", row.note());
        result.put("transferCoverage", Map.of("businessItemsIntegrated", true, "integratedModules", List.of("rectifications", "aftersales", "todos"), "pendingModules", List.of())); return result;
    }
    public Map<String, Object> statistics(AuthService.AuthContext context, String id) {
        IdentityStore.User actor = bound(context); Row project = find(id, false); access(actor, project); return statistics(id);
    }
    private Map<String, Object> statistics(String id) {
        Map<String, Object> counts = jdbc.queryForMap("SELECT COUNT(*) AS total,COALESCE(SUM(status<>'CLOSED'),0) AS open,COALESCE(SUM(status='REVIEW'),0) AS review,COALESCE(SUM(status='CLOSED'),0) AS closed FROM rectifications WHERE project_id=? AND deleted_at IS NULL", id);
        Map<String, Object> rectifications = new LinkedHashMap<>();
        for (String key : List.of("total", "open", "review", "closed")) rectifications.put(key, ((Number) counts.get(key)).longValue());
        Map<String, Object> aftersaleCounts = jdbc.queryForMap("SELECT COUNT(*) AS total,COALESCE(SUM(status IN ('PENDING','REWORK')),0) AS pending,COALESCE(SUM(status<>'CLOSED'),0) AS open,COALESCE(SUM(status='REVIEW'),0) AS review,COALESCE(SUM(status='CLOSED'),0) AS closed FROM aftersales WHERE project_id=? AND deleted_at IS NULL", id);
        Map<String, Object> aftersales = new LinkedHashMap<>(); aftersales.put("available", true);
        for (String key : List.of("total", "pending", "open", "review", "closed")) aftersales.put(key, ((Number) aftersaleCounts.get(key)).longValue());
        return Map.of("rectifications", rectifications, "hidden", Map.of("photos", jdbc.queryForObject("SELECT COUNT(*) FROM hidden_records WHERE project_id=? AND deleted_at IS NULL", Long.class, id)), "aftersales", aftersales);
    }
    private Map<String, Object> snapshot(Row row) { return detail(row, new IdentityStore.User("", "", "SUPER_ADMIN", "ACTIVE")); }
    private void audit(String projectId, String actor, String action, Object before, Object after, String requestId) {
        jdbc.update("INSERT INTO project_audit_events(project_id,actor_user_id,action,request_id,before_snapshot,after_snapshot) VALUES (?,?,?,?,?,?)", projectId, actor, action, requestId, before == null ? null : JSON.toJson(before), after == null ? null : JSON.toJson(after));
    }
    private static void optional(Map<String, Object> map, String key, Object value) { if (value != null) map.put(key, value); }
    private void access(IdentityStore.User actor, Row project) { if (!management(actor) && !(PersonnelRole.isProjectManager(actor.role()) && project.managerId().equals(actor.id())) && !(MEMBER_ROLES.contains(actor.role()) && isMember(project.id(), actor.id()))) throw forbidden(); }
    private void requireMemberManagement(IdentityStore.User actor, Row project) { access(actor, project); if (!management(actor) && !project.managerId().equals(actor.id())) throw forbidden(); }
    private static boolean management(IdentityStore.User actor) { return "SUPER_ADMIN".equals(actor.role()) || "ADMIN".equals(actor.role()); }
    private static void requireManagement(IdentityStore.User actor) { if (!management(actor)) throw forbidden(); }
    private static IdentityStore.User bound(AuthService.AuthContext context) {
        if (context == null || context.user() == null || context.identity() == null || context.identity().boundUserId() == null || !context.user().id().equals(context.identity().boundUserId()) || !"ACTIVE".equals(context.user().status())) throw forbidden();
        if ("AFTERSALES_REVIEWER".equals(context.user().role())) throw forbidden();
        return context.user();
    }
    private <T> T mutate(AuthService.AuthContext context, Function<IdentityStore.User, T> operation) {
        bound(context);
        try {
            return transactions.execute(transaction -> {
                jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE", Integer.class);
                List<IdentityStore.User> rows = jdbc.query("SELECT id,display_name,role,status,permission_version FROM p0_users WHERE id=? AND deleted_at IS NULL FOR UPDATE", (rs, n) -> new IdentityStore.User(rs.getString("id"), rs.getString("display_name"), rs.getString("role"), rs.getString("status"), rs.getLong("permission_version")), context.user().id());
                if (rows.isEmpty() || !"ACTIVE".equals(rows.get(0).status())) throw new ApiException(401, "ACCOUNT_DISABLED", "账号已停用，请重新登录");
                IdentityStore.User actor = rows.get(0);
                if (actor.permissionVersion() != context.identity().permissionVersion()) throw new ApiException(401, "PERMISSIONS_CHANGED", "权限已更新，请重新登录");
                if ("AFTERSALES_REVIEWER".equals(actor.role())) throw forbidden();
                if (jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=? AND provider=? AND tenant_key=? AND external_id=?", Integer.class, actor.id(), context.identity().provider().id(), context.identity().tenant(), context.identity().externalId()) == 0) throw new ApiException(401, "IDENTITY_REVOKED", "身份绑定已变更，请重新登录");
                return operation.apply(actor);
            });
        } catch (DuplicateKeyException duplicate) { throw conflict("PROJECT_CONFLICT", "项目编号或授权关系已存在，请刷新后重试"); }
    }
    private static void version(Row project, Long expected) { if (expected == null || expected < 1) throw invalid("请提供当前项目版本"); if (project.version() != expected) throw conflict("VERSION_CONFLICT", "项目资料或成员已变更，请刷新后重试"); }
    private static void identifier(String id) { if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw invalid("项目、人员或邀请标识格式无效"); }
    private static void pagination(int page, int size) { if (page < 1 || page > 100000 || size < 1 || size > 100) throw invalid("分页范围无效"); }
    private static void projectStatus(String status) { if (status == null || !STATUSES.contains(status)) throw invalid("项目状态无效"); }
    private static String provider(String source) { if (!"wecom".equals(source) && !"wechat".equals(source)) throw invalid("请选择企业微信或微信身份来源"); return source; }
    private static String field(String value, int max, boolean required, boolean multiline) {
        if (value == null || value.isBlank()) { if (required) throw invalid("必填项目资料不能为空"); return null; }
        String clean = value.strip();
        if (clean.codePointCount(0, clean.length()) > max || clean.chars().anyMatch(c -> Character.isISOControl(c) && (!multiline || c != '\n' && c != '\r' && c != '\t'))) throw invalid("项目资料过长或含无效字符");
        return clean;
    }
    private static String phone(String value, int max) { if (value == null || value.isBlank()) return null; if (value.length() > max || !value.matches("[0-9+() -]+")) throw invalid("电话格式无效或过长"); return value.strip(); }
    private static String search(String value) { if (value.length() > 100) throw invalid("搜索内容过长"); return "%" + value.strip().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"; }
    private static ApiException invalid(String message) { return new ApiException(400, "INVALID_REQUEST", message); }
    private static ApiException conflict(String code, String message) { return new ApiException(409, code, message); }
    private static ApiException forbidden() { return new ApiException(403, "PROJECT_OPERATION_FORBIDDEN", "当前账号没有该项目操作权限"); }
}
