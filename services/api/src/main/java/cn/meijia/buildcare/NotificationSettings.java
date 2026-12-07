package cn.meijia.buildcare;

import java.net.URI;
import java.time.ZoneId;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** 默认完全关闭；不接受自定义腾讯端点、代理回退、收件人或消息URL。 */
@Component
final class NotificationSettings {
    private final Environment env;
    private final P0Settings p0;
    NotificationSettings(Environment env, P0Settings p0) { this.env=env; this.p0=p0; }
    boolean enabled() { return env.getProperty("NOTIFICATIONS_ENABLED",Boolean.class,false); }
    boolean dailyEnabled() { return enabled() && env.getProperty("NOTIFICATIONS_DAILY_ENABLED",Boolean.class,false); }
    int batchSize() { return bounded("NOTIFICATIONS_BATCH_SIZE",5,1,20); }
    int maxAttempts() { return bounded("NOTIFICATIONS_MAX_ATTEMPTS",3,1,5); }
    int leaseSeconds() { return 90; }
    static ZoneId zone() { return ZoneId.of("Asia/Shanghai"); }
    String origin() { return "https://gczg.mmjai.cn"; }
    String corpId() { return p0.wecom()==null?"":p0.wecom().corpId(); }
    String agentId() { return p0.wecom()==null?"":p0.wecom().agentId(); }
    String secret() { return p0.wecom()==null?"":p0.wecom().secret(); }
    void validateEnabled() {
        if (!enabled()) return;
        p0.validateNetworkConfiguration();
        if (!p0.configured(Provider.WECOM) || !p0.egressProxyConfigured()
                || !origin().equals(strip(p0.publicBaseUrl())) || !agentId().matches("[1-9][0-9]{0,9}"))
            throw new IllegalStateException("通知启用前必须配置本项目HTTPS源地址、企微应用和完整受控固定出口");
    }
    private static String strip(String value) { return value==null?"":value.replaceAll("/+$",""); }
    private int bounded(String key,int fallback,int min,int max) {
        int value=env.getProperty(key,Integer.class,fallback);
        if(value<min||value>max)throw new IllegalStateException("通知调度参数超出允许范围");
        return value;
    }
    @Override public String toString() { return "NotificationSettings[redacted]"; }
}
