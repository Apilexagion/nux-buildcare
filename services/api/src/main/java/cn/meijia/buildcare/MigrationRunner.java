package cn.meijia.buildcare;

import java.util.Map;
import java.util.Set;
import org.flywaydb.core.Flyway;

/** 一次性前向迁移：不创建Spring上下文、HTTP端口或OAuth客户端。 */
final class MigrationRunner {
    record Connection(String url, String username, String password) {
        @Override public String toString() { return "MigrationConnection[redacted]"; }
    }
    private MigrationRunner() {}
    static Connection connection(Map<String, String> environment) {
        String host = required(environment, "MYSQL_HOST"), port = required(environment, "MYSQL_PORT");
        String database = required(environment, "MYSQL_DATABASE"), ssl = required(environment, "MYSQL_SSL_MODE");
        if (!host.matches("[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?")
                || !port.matches("[1-9][0-9]{0,4}") || Integer.parseInt(port) > 65535
                || !Set.of("nux_buildcare", "nux_buildcare_test").contains(database)
                || !Set.of("DISABLED", "PREFERRED", "REQUIRED", "VERIFY_CA", "VERIFY_IDENTITY").contains(ssl))
            throw new IllegalArgumentException("迁移连接仅允许本项目数据库与明确的连接参数");
        String url = "jdbc:mysql://" + host + ":" + port + "/" + database
                + "?useUnicode=true&characterEncoding=UTF-8&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
                + "&connectTimeout=5000&socketTimeout=10000&allowPublicKeyRetrieval=true&sslMode=" + ssl;
        return new Connection(url, required(environment, "MYSQL_USERNAME"), required(environment, "MYSQL_PASSWORD"));
    }
    static void run(Map<String, String> environment) {
        Connection connection = connection(environment);
        Flyway.configure().dataSource(connection.url(), connection.username(), connection.password())
                .locations("classpath:db/migration").cleanDisabled(true).validateMigrationNaming(true)
                .load().migrate();
    }
    private static String required(Map<String, String> environment, String name) {
        String value = environment.get(name);
        if (value == null || value.isBlank() || value.indexOf('\0') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
            throw new IllegalArgumentException("缺少或无效的迁移环境变量：" + name);
        return value;
    }
}
