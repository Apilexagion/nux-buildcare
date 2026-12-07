package cn.meijia.buildcare;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "p0")
public record P0Settings(String environment, String publicBaseUrl, int oauthStateTtlSeconds,
        String egressProxyHost, int egressProxyPort, Wecom wecom, Wechat wechat, Wedrive wedrive) {
    public record Wecom(String corpId, String agentId, String secret, String initialAdminUserId) {
        @Override public String toString() { return "Wecom[redacted]"; }
    }
    public record Wechat(String appId, String secret) {
        @Override public String toString() { return "Wechat[redacted]"; }
    }
    public record Wedrive(String spaceId) {}

    public boolean isProduction() { return "production".equalsIgnoreCase(environment); }
    public boolean publicUrlConfigured() {
        if (!present(publicBaseUrl)) return false;
        try {
            URI uri = URI.create(publicBaseUrl);
            boolean localHttp = !isProduction() && "http".equalsIgnoreCase(uri.getScheme())
                    && ("localhost".equalsIgnoreCase(uri.getHost()) || "127.0.0.1".equals(uri.getHost()));
            return ("https".equalsIgnoreCase(uri.getScheme()) || localHttp) && present(uri.getHost())
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                    && (uri.getPath().isEmpty() || "/".equals(uri.getPath()));
        } catch (IllegalArgumentException ignored) { return false; }
    }
    public boolean configured(Provider provider) {
        if (!publicUrlConfigured()) return false;
        return provider == Provider.WECOM
                ? wecom != null && present(wecom.corpId()) && present(wecom.agentId()) && present(wecom.secret())
                : wechat != null && present(wechat.appId()) && present(wechat.secret());
    }
    public String tenant(Provider provider) { return provider == Provider.WECOM ? wecom.corpId() : wechat.appId(); }
    public String callbackUrl(Provider provider) {
        return publicBaseUrl.replaceAll("/+$", "") + "/api/v1/auth/" + provider.id() + "/callback";
    }
    public static boolean present(String value) { return value != null && !value.isBlank(); }
    // 配置对象不得通过默认 record.toString() 将凭证写入日志。
    @Override public String toString() { return "P0Settings[redacted]"; }
}
