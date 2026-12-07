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
                "GRANT DELETE ON `nux_buildcare`.`files` TO `u`@`%`", "GRANT UPDATE ON `nux_buildcare`.`file_links` TO `u`@`%`",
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
    @Test void developmentDoesNotReadDatabaseOrChangeExistingAccounts() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        P0Settings settings = new P0Settings("development", "", 300, "", 0, null, null, null);
        new RuntimeDatabaseGuard(settings, new MockEnvironment(), jdbc);
        verifyNoInteractions(jdbc);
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
