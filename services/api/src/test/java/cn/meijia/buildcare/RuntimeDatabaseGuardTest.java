package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

class RuntimeDatabaseGuardTest {
    private List<String> grants() {
        List<String> grants = new ArrayList<>();
        grants.add("GRANT USAGE ON *.* TO `buildcare_runtime`@`%`");
        RuntimeDatabaseGuard.REQUIRED.forEach((table, privileges) -> grants.add("GRANT "
                + String.join(", ", privileges.stream().sorted().toList()) + " ON `nux_buildcare`.`" + table + "` TO `buildcare_runtime`@`%`"));
        return grants;
    }
    @Test void acceptsOnlyCompleteTableScopedRuntimeGrants() {
        assertDoesNotThrow(() -> RuntimeDatabaseGuard.validate("nux_buildcare", "NONE", grants()));
        for (String forbidden : List.of("GRANT ALL PRIVILEGES ON `nux_buildcare`.* TO `u`@`%`", "GRANT DROP ON `nux_buildcare`.`p0_users` TO `u`@`%`",
                "GRANT DELETE ON `nux_buildcare`.`p0_auth_audit` TO `u`@`%`", "GRANT UPDATE ON `nux_buildcare`.`personnel_audit_events` TO `u`@`%`",
                "GRANT DELETE ON `nux_buildcare`.`project_audit_events` TO `u`@`%`", "GRANT UPDATE ON `nux_buildcare`.`project_audit_events` TO `u`@`%`",
                "GRANT DELETE ON `nux_buildcare`.`projects` TO `u`@`%`", "GRANT UPDATE ON `nux_buildcare`.`project_members` TO `u`@`%`",
                "GRANT DELETE ON `nux_buildcare`.`files` TO `u`@`%`", "GRANT DELETE ON `nux_buildcare`.`file_links` TO `u`@`%`",
                "GRANT INSERT ON `nux_buildcare`.`file_capacity` TO `u`@`%`", "GRANT DELETE ON `nux_buildcare`.`business_events` TO `u`@`%`",
                "GRANT UPDATE ON `nux_buildcare`.`rectification_submissions` TO `u`@`%`", "GRANT DELETE ON `nux_buildcare`.`notification_outbox` TO `u`@`%`",
                "GRANT SELECT ON *.* TO `u`@`%`", "GRANT `power_role`@`%` TO `u`@`%`", "GRANT SELECT ON `another_project`.`p0_users` TO `u`@`%`",
                "GRANT SELECT ON `nux_buildcare`.`p0_users` TO `u`@`%` WITH GRANT OPTION")) {
            List<String> changed = grants(); changed.add(forbidden);
            assertThrows(IllegalStateException.class, () -> RuntimeDatabaseGuard.validate("nux_buildcare", "NONE", changed), forbidden);
        }
    }
    @Test void rejectsMissingPrivilegesDifferentDatabaseAndActiveRole() {
        List<String> missing = grants(); missing.remove(missing.size() - 1);
        assertThrows(IllegalStateException.class, () -> RuntimeDatabaseGuard.validate("nux_buildcare", "NONE", missing));
        assertThrows(IllegalStateException.class, () -> RuntimeDatabaseGuard.validate("other_project", "NONE", grants()));
        assertThrows(IllegalStateException.class, () -> RuntimeDatabaseGuard.validate("nux_buildcare", "`role`@`%`", grants()));
    }
    @Test void p4RequiresAllFiveNewTablesWithoutGrantingHistoricalMutationOrPhysicalDelete() {
        assertEquals(41, RuntimeDatabaseGuard.REQUIRED.size());
        for (String table : List.of("aftersales", "aftersale_submissions", "aftersale_reviews", "super_data_revisions", "super_deleted_records")) {
            assertEquals(table.equals("aftersales") ? java.util.Set.of("SELECT", "INSERT", "UPDATE") : java.util.Set.of("SELECT", "INSERT"), RuntimeDatabaseGuard.REQUIRED.get(table));
            List<String> missing = grants(); missing.removeIf(grant -> grant.contains(".`" + table + "`"));
            assertThrows(IllegalStateException.class, () -> RuntimeDatabaseGuard.validate("nux_buildcare", "NONE", missing), table);
            for (String privilege : table.equals("aftersales") ? List.of("DELETE", "DROP", "TRIGGER") : List.of("UPDATE", "DELETE", "DROP", "TRIGGER")) {
                List<String> extra = grants(); extra.add("GRANT " + privilege + " ON `nux_buildcare`.`" + table + "` TO `u`@`%`");
                assertThrows(IllegalStateException.class, () -> RuntimeDatabaseGuard.validate("nux_buildcare", "NONE", extra), table + ":" + privilege);
            }
        }
    }
    @Test void rowLockTablesRequireUpdatePrivilegeForSelectForUpdate() {
        // 绑定与文件关联在生产用 SELECT ... FOR UPDATE 修并发；MySQL 要求该表同时有 UPDATE 权限。
        assertEquals(java.util.Set.of("SELECT", "INSERT", "UPDATE"), RuntimeDatabaseGuard.REQUIRED.get("p0_user_identities"));
        assertEquals(java.util.Set.of("SELECT", "INSERT", "UPDATE"), RuntimeDatabaseGuard.REQUIRED.get("file_links"));
        for (String table : List.of("p0_user_identities", "file_links")) {
            List<String> lackingUpdate = grants();
            lackingUpdate.removeIf(g -> g.contains(".`" + table + "`"));
            lackingUpdate.add("GRANT SELECT, INSERT ON `nux_buildcare`.`" + table + "` TO `buildcare_runtime`@`%`");
            assertThrows(IllegalStateException.class, () -> RuntimeDatabaseGuard.validate("nux_buildcare", "NONE", lackingUpdate), table);
            assertDoesNotThrow(() -> RuntimeDatabaseGuard.validate("nux_buildcare", "NONE", grants()), table);
        }
    }
    @Test void developmentDoesNotReadDatabaseOrChangeExistingAccounts() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        P0Settings settings = new P0Settings("development", "", 300, "", 0, null, null, null);
        new RuntimeDatabaseGuard(settings, new MockEnvironment(), jdbc);
        verifyNoInteractions(jdbc);
    }
    @Test void p5RequiresSevenTablesAndApiCannotInsertNasReceiptsOrChangeAppendOnlyEvidence(){
        for(String table:List.of("file_archive_objects","file_archive_jobs","file_archive_receipts","file_archive_events","notification_attempt_events","notification_daily_buckets","notification_daily_items")){
            List<String> missing=grants();missing.removeIf(g->g.contains(".`"+table+"`"));assertThrows(IllegalStateException.class,()->RuntimeDatabaseGuard.validate("nux_buildcare","NONE",missing));
            List<String> extra=grants();extra.add("GRANT DELETE ON `nux_buildcare`.`"+table+"` TO `u`@`%`");assertThrows(IllegalStateException.class,()->RuntimeDatabaseGuard.validate("nux_buildcare","NONE",extra));
            if(!table.equals("file_archive_objects")&&!table.equals("file_archive_jobs")){
                List<String> mutation=grants();mutation.add("GRANT UPDATE ON `nux_buildcare`.`"+table+"` TO `u`@`%`");assertThrows(IllegalStateException.class,()->RuntimeDatabaseGuard.validate("nux_buildcare","NONE",mutation));
            }
        }
        assertEquals(java.util.Set.of("SELECT"),RuntimeDatabaseGuard.REQUIRED.get("file_archive_receipts"));
        List<String> inserted=grants();inserted.add("GRANT INSERT ON `nux_buildcare`.`file_archive_receipts` TO `u`@`%`");assertThrows(IllegalStateException.class,()->RuntimeDatabaseGuard.validate("nux_buildcare","NONE",inserted));
    }
    @Test void p5ManualRetryAuthorizationIsAppendOnlyAndReadInsertOnly(){
        assertEquals(java.util.Set.of("SELECT","INSERT"),RuntimeDatabaseGuard.REQUIRED.get("notification_manual_retries"));
        List<String> missing=grants();missing.removeIf(g->g.contains(".`notification_manual_retries`"));
        assertThrows(IllegalStateException.class,()->RuntimeDatabaseGuard.validate("nux_buildcare","NONE",missing));
        for(String privilege:List.of("UPDATE","DELETE","TRIGGER","DROP")){
            List<String> extra=grants();extra.add("GRANT "+privilege+" ON `nux_buildcare`.`notification_manual_retries` TO `u`@`%`");
            assertThrows(IllegalStateException.class,()->RuntimeDatabaseGuard.validate("nux_buildcare","NONE",extra),privilege);
        }
    }
    @Test void productionRejectsRuntimeFlywayBeforeDatabaseAccess() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        P0Settings settings = new P0Settings("production", "", 300, "", 0, null, null, null);
        assertThrows(IllegalStateException.class, () -> new RuntimeDatabaseGuard(settings, new MockEnvironment(), jdbc));
        verifyNoInteractions(jdbc);
    }
    @Test void migrationConnectionRequiresExplicitProjectTargetAndRedactsSecrets() {
        Map<String,String> env = Map.of("MYSQL_HOST","mysql","MYSQL_PORT","3306","MYSQL_DATABASE","nux_buildcare_test",
                "MYSQL_SSL_MODE","DISABLED","MYSQL_USERNAME","test_migrator","MYSQL_PASSWORD","fixture-password");
        MigrationRunner.Connection connection = MigrationRunner.connection(env);
        assertFalse(connection.toString().contains("fixture-password"));
        assertTrue(connection.url().contains("/nux_buildcare_test?"));
        for (String key : env.keySet()) {
            var missing = new java.util.HashMap<>(env); missing.remove(key);
            assertThrows(IllegalArgumentException.class, () -> MigrationRunner.connection(missing));
        }
        var attack = new java.util.HashMap<>(env); attack.put("MYSQL_HOST", "mysql/other?x=");
        assertThrows(IllegalArgumentException.class, () -> MigrationRunner.connection(attack));
        attack.put("MYSQL_HOST", "mysql"); attack.put("MYSQL_DATABASE", "other_project");
        assertThrows(IllegalArgumentException.class, () -> MigrationRunner.connection(attack));
    }
}
