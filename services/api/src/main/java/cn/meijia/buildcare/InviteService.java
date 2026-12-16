package cn.meijia.buildcare;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class InviteService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final IdentityStore identities;
    private final Clock clock;
    record Invite(String id, String targetUserId, String provider, String tenant, String verificationHash,
                  int attempts, Instant expiresAt, Instant consumedAt, Instant revokedAt,
                  String projectId, String issuerUserId) {}
    private record Outcome(String userId, ApiException error) {}
    public InviteService(JdbcTemplate jdbc, TransactionTemplate transactions, IdentityStore identities, Clock clock) {
        this.jdbc = jdbc; this.transactions = transactions; this.identities = identities; this.clock = clock;
    }
    /** 六位码空间有限：签发前避开历史哈希，防止唯一键冲突被误报为数据库不可用。 */
    public static String uniqueCode(JdbcTemplate jdbc) {
        for (int attempt = 0; attempt < 32; attempt++) {
            String candidate = Secrets.randomVerificationCode();
            Long used = jdbc.queryForObject("SELECT COUNT(*) FROM p0_identity_invites WHERE token_hash=?", Long.class, Secrets.hash(candidate));
            if (used != null && used == 0) return candidate;
        }
        throw new ApiException(503, "INVITE_CODE_EXHAUSTED", "可用邀请码暂时不足，请稍后重试");
    }
    public String consume(AuthService.AuthContext context, String code, String requestId) {
        if (code == null || !code.matches("[0-9]{6}"))
            throw new ApiException(400, "INVITE_INVALID", "邀请码格式无效，请输入六位数字");
        Outcome outcome;
        try {
            outcome = transactions.execute(status -> consumeLocked(context, code, requestId));
        } catch (DuplicateKeyException ex) {
            // 唯一约束是并发绑定的最终保护；回滚整个事务，不泄露冲突身份。
            throw new ApiException(409, "IDENTITY_CONFLICT", "该身份或人员已存在其他绑定，请联系管理员");
        }
        if (outcome == null) throw new ApiException(503, "INVITE_RETRY_REQUIRED", "暂时无法绑定，请稍后重试");
        if (outcome.error() != null) throw outcome.error();
        return outcome.userId();
    }
    private Outcome consumeLocked(AuthService.AuthContext context, String code, String requestId) {
        // 与人员变更、签发/撤销和初始超管使用同一锁顺序，避免停用与绑定交错。
        jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE", Integer.class);
        List<Invite> rows = jdbc.query("SELECT * FROM p0_identity_invites WHERE token_hash=? FOR UPDATE", (rs, row) ->
                new Invite(rs.getString("id"), rs.getString("target_user_id"), rs.getString("provider"), rs.getString("tenant_key"),
                        rs.getString("verification_hash"), rs.getInt("verification_attempts"), rs.getTimestamp("expires_at").toInstant(),
                        instant(rs.getTimestamp("consumed_at")), instant(rs.getTimestamp("revoked_at")), rs.getString("project_id"), rs.getString("issued_by")), Secrets.hash(code));
        if (rows.isEmpty()) return failure(400, "INVITE_INVALID", "邀请无效，请联系管理员重新生成");
        Invite invite = rows.get(0);
        if (invite.consumedAt() != null) return failure(409, "INVITE_ALREADY_USED", "邀请已使用，请勿重复绑定");
        if (invite.revokedAt() != null) return failure(410, "INVITE_REVOKED", "邀请已撤销，请联系管理员");
        if (!invite.expiresAt().isAfter(clock.instant())) return failure(410, "INVITE_EXPIRED", "邀请已过期，请联系管理员");
        if (invite.attempts() >= 5) return failure(423, "INVITE_LOCKED", "核验失败次数过多，请联系管理员");
        AuthService.SessionIdentity identity = context.identity();
        if (!invite.provider().equals(identity.provider().id()) || !invite.tenant().equals(identity.tenant()))
            return failure(403, "INVITE_IDENTITY_MISMATCH", "邀请与当前登录来源不匹配");
        if (!Secrets.equal(invite.verificationHash(), Secrets.hash(code))) {
            jdbc.update("UPDATE p0_identity_invites SET verification_attempts=verification_attempts+1 WHERE id=?", invite.id());
            identities.audit("INVITE_VERIFICATION_FAILED", invite.targetUserId(), requestId);
            // 返回失败值而非在事务内抛出，以持久保存错误次数。
            return failure(400, "INVITE_VERIFICATION_FAILED", "核验码错误，请核实后重试");
        }
        List<IdentityStore.User> users = jdbc.query("SELECT id,display_name,role,status FROM p0_users WHERE id=? AND deleted_at IS NULL FOR UPDATE",
                (rs, row) -> new IdentityStore.User(rs.getString("id"), rs.getString("display_name"), rs.getString("role"), rs.getString("status")), invite.targetUserId());
        if (users.isEmpty() || !"ACTIVE".equals(users.get(0).status())) return failure(403, "INVITE_TARGET_UNAVAILABLE", "受邀账号不可用，请联系管理员");
        if ("SUPER_ADMIN".equals(users.get(0).role())) return failure(403, "INVITE_ROLE_FORBIDDEN", "超级管理员不得通过邀请绑定");
        String preferredProvider = jdbc.queryForObject("SELECT preferred_provider FROM p0_users WHERE id=?", String.class, invite.targetUserId());
        int bindingCount = jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=?", Integer.class, invite.targetUserId());
        if (invite.projectId() != null) {
            Outcome failure = projectScopeFailure(invite, users.get(0), preferredProvider, bindingCount);
            if (failure != null) return failure;
        }
        if (bindingCount == 0 && preferredProvider != null && !preferredProvider.equals(identity.provider().id()))
            return failure(403, "INVITE_IDENTITY_MISMATCH", "首次绑定必须匹配人员档案选择的身份来源");
        IdentityStore.User current = identities.find(identity.provider(), identity.tenant(), identity.externalId());
        if (current != null && !current.id().equals(invite.targetUserId())) return failure(409, "IDENTITY_CONFLICT", "当前身份已绑定其他人员，请联系管理员");
        List<String> targetIdentities = jdbc.queryForList("SELECT external_id FROM p0_user_identities WHERE user_id=? AND provider=? AND tenant_key=? FOR UPDATE",
                String.class, invite.targetUserId(), identity.provider().id(), identity.tenant());
        if (!targetIdentities.isEmpty() && !targetIdentities.get(0).equals(identity.externalId()))
            return failure(409, "IDENTITY_CONFLICT", "受邀人员已绑定其他身份，请联系管理员");
        if (current == null) jdbc.update("INSERT INTO p0_user_identities(id,user_id,provider,tenant_key,external_id) VALUES (?,?,?,?,?)",
                UUID.randomUUID().toString(), invite.targetUserId(), identity.provider().id(), identity.tenant(), identity.externalId());
        if (bindingCount == 0 && preferredProvider == null)
            jdbc.update("UPDATE p0_users SET preferred_provider=? WHERE id=?", identity.provider().id(), invite.targetUserId());
        int changed = jdbc.update("UPDATE p0_identity_invites SET consumed_at=? WHERE id=? AND consumed_at IS NULL", Timestamp.from(clock.instant()), invite.id());
        if (changed != 1) throw new IllegalStateException("邀请消费状态冲突");
        identities.audit("INVITE_CONSUMED", invite.targetUserId(), requestId);
        return new Outcome(invite.targetUserId(), null);
    }
    /** 项目签发者无权关联既有全局人员身份；消费时在同安全锁内重新核验全部授权。 */
    private Outcome projectScopeFailure(Invite invite, IdentityStore.User target, String preferredProvider, int bindingCount) {
        List<String> grants = jdbc.queryForList("SELECT m.project_id FROM project_members m JOIN projects p ON p.id=m.project_id WHERE m.user_id=? AND p.deleted_at IS NULL UNION SELECT id FROM projects WHERE manager_id=? AND deleted_at IS NULL", String.class, target.id(), target.id());
        if (!List.of("DESIGNER", "WORKER", "CUSTOMER").contains(target.role()) || bindingCount != 0
                || !invite.provider().equals(preferredProvider) || grants.size() != 1 || !invite.projectId().equals(grants.get(0))
                || jdbc.queryForObject("SELECT COUNT(*) FROM project_members WHERE project_id=? AND user_id=?", Integer.class, invite.projectId(), target.id()) != 1)
            return failure(403, "PROJECT_INVITE_SCOPE_CHANGED", "项目邀请的首次绑定或授权范围已变更，请由人员管理员重新核验");
        List<String> managers = jdbc.queryForList("SELECT manager_id FROM projects WHERE id=? AND deleted_at IS NULL FOR UPDATE", String.class, invite.projectId());
        if (managers.isEmpty()) return failure(403, "PROJECT_INVITE_SCOPE_CHANGED", "项目授权已变更，请由人员管理员重新核验");
        List<IdentityStore.User> issuers = jdbc.query("SELECT id,display_name,role,status FROM p0_users WHERE id=? AND deleted_at IS NULL FOR UPDATE", (rs, row) -> new IdentityStore.User(rs.getString("id"), rs.getString("display_name"), rs.getString("role"), rs.getString("status")), invite.issuerUserId());
        if (issuers.isEmpty()) return failure(403, "PROJECT_INVITE_ISSUER_UNAVAILABLE", "邀请签发人的授权已变更，请重新申请邀请");
        IdentityStore.User issuer = issuers.get(0);
        boolean manager = PersonnelRole.isProjectManager(issuer.role()) && managers.get(0).equals(issuer.id());
        if (!"ACTIVE".equals(issuer.status()) || !("ADMIN".equals(issuer.role()) || "SUPER_ADMIN".equals(issuer.role()) || manager)
                || jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=?", Integer.class, issuer.id()) == 0)
            return failure(403, "PROJECT_INVITE_ISSUER_UNAVAILABLE", "邀请签发人的授权已变更，请重新申请邀请");
        return null;
    }
    private static Instant instant(Timestamp value) { return value == null ? null : value.toInstant(); }
    private Outcome failure(int status, String code, String message) { return new Outcome(null, new ApiException(status, code, message)); }
}
