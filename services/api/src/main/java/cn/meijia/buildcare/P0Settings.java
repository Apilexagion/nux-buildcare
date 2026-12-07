package cn.meijia.buildcare;

import java.net.URI;
import java.util.Locale;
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
                    && (uri.getPort() == -1 || uri.getPort() >= 1 && uri.getPort() <= 65535)
                    && (uri.getPath().isEmpty() || "/".equals(uri.getPath()))
                    && (!isProduction() || publicDnsName(uri.getHost()));
        } catch (IllegalArgumentException ignored) { return false; }
    }
    public boolean egressProxyConfigured() {
        return present(egressProxyHost) && proxyHostValid(egressProxyHost) && egressProxyPort >= 1 && egressProxyPort <= 65535;
    }
    /** 启动时校验，不进行 DNS 或网络探测，也不输出配置值。 */
    public void validateNetworkConfiguration() {
        if (!"development".equalsIgnoreCase(environment) && !isProduction())
            throw new IllegalStateException("P0_ENVIRONMENT 必须明确为 development 或 production");
        boolean hostGiven = present(egressProxyHost);
        if ((hostGiven || egressProxyPort != 0) && !egressProxyConfigured())
            throw new IllegalStateException("固定出口代理主机与端口必须完整且有效");
        if (isProduction() && !publicUrlConfigured())
            throw new IllegalStateException("生产环境必须配置有效 HTTPS 公网源地址");
        if (isProduction() && !egressProxyConfigured())
            throw new IllegalStateException("生产环境必须配置受控固定出口代理，禁止直接出站");
    }
    private static boolean proxyHostValid(String host) {
        if (!host.equals(host.trim()) || host.length() > 253) return false;
        if (host.matches("[0-9.]+")) {
            String[] octets = host.split("\\.", -1);
            if (octets.length != 4) return false;
            for (String octet : octets) {
                if (!octet.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(octet) > 255) return false;
            }
            return true;
        }
        for (String label : host.split("\\.", -1))
            if (label.length() > 63 || !label.matches("[a-zA-Z0-9](?:[a-zA-Z0-9-]*[a-zA-Z0-9])?")) return false;
        return true;
    }
    private static boolean publicDnsName(String host) {
        String value = host.toLowerCase(Locale.ROOT);
        if (!value.matches("(?=.{1,253}$)[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+")) return false;
        for (String label : value.split("\\.")) if (label.length() > 63) return false;
        if (value.matches("[0-9.]+")) return false;
        for (String suffix : new String[]{"localhost", "local", "internal", "lan", "home", "test", "invalid", "example", "example.com", "example.net", "example.org"})
            if (value.equals(suffix) || value.endsWith("." + suffix)) return false;
        String lastLabel = value.substring(value.lastIndexOf('.') + 1);
        return lastLabel.matches("[a-z]{2,63}|xn--[a-z0-9-]{2,59}");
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
