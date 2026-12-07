package cn.meijia.buildcare;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class IdentityStore {
    public record User(String id, String displayName, String role, String status, long permissionVersion) {
        public User(String id, String displayName, String role, String status) { this(id, displayName, role, status, 1); }
    }
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final P0Settings settings;
    public IdentityStore(JdbcTemplate jdbc, TransactionTemplate transactions, P0Settings settings) {
        this.jdbc = jdbc; this.transactions = transactions; this.settings = settings;
    }
    public User find(Provider provider, String tenant, String externalId) {
        List<User> rows = jdbc.query("SELECT u.id,u.display_name,u.role,u.status,u.permission_version FROM p0_user_identities i JOIN p0_users u ON u.id=i.user_id WHERE i.provider=? AND i.tenant_key=? AND i.external_id=?",
                this::user, provider.id(), tenant, externalId);
        return rows.isEmpty() ? null : rows.get(0);
    }
    public User bootstrapIfAllowed(Provider provider, String tenant, String externalId, String requestId) {
        User existing = find(provider, tenant, externalId);
        if (existing != null) return existing;
        boolean exactConfiguredAdmin = provider == Provider.WECOM && settings.wecom() != null
                && P0Settings.present(settings.wecom().initialAdminUserId())
                && tenant.equals(settings.wecom().corpId())
                && externalId.equals(settings.wecom().initialAdminUserId());
        if (!exactConfiguredAdmin) return null;
        return transactions.execute(status -> {
            jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE", Integer.class);
            User again = find(provider, tenant, externalId);
            if (again != null) return again;
            String userId = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO p0_users(id,display_name,role,status) VALUES (?,?,'SUPER_ADMIN','ACTIVE')", userId, "初始超级管理员");
            jdbc.update("INSERT INTO p0_user_identities(id,user_id,provider,tenant_key,external_id) VALUES (?,?,?,?,?)",
                    UUID.randomUUID().toString(), userId, provider.id(), tenant, externalId);
            audit("BOOTSTRAP_SUPER_ADMIN", userId, requestId);
            return find(provider, tenant, externalId);
        });
    }
    void audit(String action, String userId, String requestId) {
        jdbc.update("INSERT INTO p0_auth_audit(action,user_id,request_id) VALUES (?,?,?)", action, userId, requestId);
    }
    private User user(ResultSet rs, int row) throws SQLException {
        return new User(rs.getString("id"), rs.getString("display_name"), rs.getString("role"), rs.getString("status"), rs.getLong("permission_version"));
    }
}
