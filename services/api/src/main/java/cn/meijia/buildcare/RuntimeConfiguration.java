package cn.meijia.buildcare;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
public class RuntimeConfiguration {
    @Bean Clock clock() { return Clock.systemUTC(); }
    @Bean Object productionSessionGuard(P0Settings settings, Environment environment) {
        settings.validateNetworkConfiguration();
        boolean secure = environment.getProperty("server.servlet.session.cookie.secure", Boolean.class, true);
        if (settings.isProduction() && !secure) throw new IllegalStateException("生产环境必须启用安全会话 Cookie");
        return new Object();
    }
}
