package cn.meijia.buildcare;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(P0Settings.class)
public class P0Application {
    public static void main(String[] args) {
        if (args.length == 1 && "--migrate-only".equals(args[0])) {
            try { MigrationRunner.run(System.getenv()); }
            catch (RuntimeException failure) {
                // 不把连接配置或异常链写入日志；Flyway迁移记录保留在目标库中。
                System.err.println("数据库前向迁移失败，请检查专用迁移账号与Flyway历史；未启动HTTP服务。");
                System.exit(1);
            }
            return;
        }
        SpringApplication.run(P0Application.class, args);
    }
}
