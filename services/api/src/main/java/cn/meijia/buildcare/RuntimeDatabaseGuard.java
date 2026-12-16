package cn.meijia.buildcare;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** production只接受逐表DML账号，阻止DDL、TRUNCATE、审计改删与角色继承。 */
@Component
@DependsOnDatabaseInitialization
final class RuntimeDatabaseGuard {
    static final Map<String, Set<String>> REQUIRED = Map.ofEntries(
            Map.entry("p0_users", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("p0_user_identities", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("p0_identity_invites", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("p0_auth_audit", Set.of("SELECT", "INSERT")),
            Map.entry("p0_oauth_diagnostics", Set.of("SELECT", "INSERT")),
            Map.entry("personnel_security_lock", Set.of("SELECT", "UPDATE")),
            Map.entry("personnel_audit_events", Set.of("SELECT", "INSERT")),
            Map.entry("projects", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("project_members", Set.of("SELECT", "INSERT", "DELETE")),
            Map.entry("project_audit_events", Set.of("SELECT", "INSERT")),
            Map.entry("files", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("file_uploads", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("file_upload_parts", Set.of("SELECT", "INSERT")),
            Map.entry("file_transfer_jobs", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("file_links", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("file_capacity", Set.of("SELECT", "UPDATE")),
            Map.entry("file_events", Set.of("SELECT", "INSERT")),
            Map.entry("rectifications", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("rectification_submissions", Set.of("SELECT", "INSERT")),
            Map.entry("rectification_reviews", Set.of("SELECT", "INSERT")),
            Map.entry("hidden_records", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("hidden_record_versions", Set.of("SELECT", "INSERT")),
            Map.entry("aftersales", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("aftersale_submissions", Set.of("SELECT", "INSERT")),
            Map.entry("aftersale_reviews", Set.of("SELECT", "INSERT")),
            Map.entry("super_data_revisions", Set.of("SELECT", "INSERT")),
            Map.entry("super_deleted_records", Set.of("SELECT", "INSERT")),
            Map.entry("business_command_keys", Set.of("SELECT", "INSERT")),
            Map.entry("business_audit_events", Set.of("SELECT", "INSERT")),
            Map.entry("business_events", Set.of("SELECT", "INSERT")),
            Map.entry("work_todos", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("notification_outbox", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("file_archive_objects", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("file_archive_jobs", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("file_archive_receipts", Set.of("SELECT")),
            Map.entry("file_archive_events", Set.of("SELECT", "INSERT")),
            Map.entry("notification_attempt_events", Set.of("SELECT", "INSERT")),
            Map.entry("notification_daily_buckets", Set.of("SELECT", "INSERT")),
            Map.entry("notification_daily_items", Set.of("SELECT", "INSERT")),
            Map.entry("notification_manual_retries", Set.of("SELECT", "INSERT")),
            Map.entry("flyway_schema_history", Set.of("SELECT")));

    RuntimeDatabaseGuard(P0Settings settings, Environment environment, JdbcTemplate jdbc) {
        if (!settings.isProduction()) return;
        if (environment.getProperty("spring.flyway.enabled", Boolean.class, true)) throw unsafe();
        validate(jdbc.queryForObject("SELECT DATABASE()", String.class),
                jdbc.queryForObject("SELECT CURRENT_ROLE()", String.class),
                jdbc.queryForList("SHOW GRANTS FOR CURRENT_USER()", String.class));
    }

    static void validate(String database, String roles, List<String> grants) {
        if (!"nux_buildcare".equals(database) || !"NONE".equals(roles) || grants == null || grants.isEmpty()) throw unsafe();
        Map<String, Set<String>> effective = new HashMap<>();
        Pattern tableGrant = Pattern.compile("^GRANT ([A-Z_, ]+) ON `nux_buildcare`\\.`([a-z0-9_]+)` TO .+$");
        for (String grant : grants) {
            if (grant == null || grant.contains("WITH GRANT OPTION") || grant.indexOf('\n') >= 0) throw unsafe();
            if (grant.matches("GRANT USAGE ON \\*\\.\\* TO .+")) continue;
            Matcher match = tableGrant.matcher(grant);
            if (!match.matches()) throw unsafe();
            Set<String> allowed = REQUIRED.get(match.group(2));
            if (allowed == null) throw unsafe();
            for (String privilege : match.group(1).split(", ")) {
                if (!allowed.contains(privilege)) throw unsafe();
                effective.computeIfAbsent(match.group(2), ignored -> new HashSet<>()).add(privilege);
            }
        }
        for (Map.Entry<String, Set<String>> table : REQUIRED.entrySet())
            if (!effective.getOrDefault(table.getKey(), Set.of()).containsAll(table.getValue())) throw unsafe();
    }
    private static IllegalStateException unsafe() {
        return new IllegalStateException("生产数据库必须先完成受控迁移、关闭运行时Flyway并使用本项目逐表最小权限账号；禁止DDL、审计改删及继承角色");
    }
}
