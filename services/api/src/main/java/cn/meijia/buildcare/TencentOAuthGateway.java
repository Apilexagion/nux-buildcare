package cn.meijia.buildcare;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import javax.net.ssl.SSLParameters;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

@Component
public class TencentOAuthGateway implements OAuthGateway {
    private final P0Settings settings;
    private final Clock clock;
    private final HttpClient http;
    private final OAuthDiagnostics diagnostics;
    private CachedToken wecomToken;
    private CachedToken wecomJsTicket;
    private record CachedToken(String value, Instant expiresAt) {
        @Override public String toString() { return "CachedToken[redacted]"; }
    }
    @Autowired public TencentOAuthGateway(P0Settings settings, Clock clock, OAuthDiagnostics diagnostics) {
        this(settings, clock, diagnostics, createClient(settings));
    }
    TencentOAuthGateway(P0Settings settings, Clock clock, OAuthDiagnostics diagnostics, HttpClient http) {
        this.settings = settings; this.clock = clock; this.diagnostics = diagnostics; this.http = http;
    }
    static HttpClient createClient(P0Settings settings) {
        settings.validateNetworkConfiguration();
        SSLParameters tls = new SSLParameters();
        tls.setEndpointIdentificationAlgorithm("HTTPS");
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .sslParameters(tls).followRedirects(HttpClient.Redirect.NEVER);
        if (settings.egressProxyConfigured()) {
            builder.proxy(ProxySelector.of(new InetSocketAddress(settings.egressProxyHost(), settings.egressProxyPort())));
        }
        return builder.build();
    }
    @Override public ExternalIdentity exchange(Provider provider, String code, String requestId) {
        if (code == null || code.isBlank() || code.length() > 2048)
            throw new ApiException(400, "OAUTH_CODE_INVALID", "授权凭据无效，请重新登录");
        if (!settings.configured(provider)) throw new ApiException(503, "PROVIDER_NOT_CONFIGURED", "身份来源尚未完成配置");
        try { return exchangeChecked(provider, code, requestId); }
        catch (IllegalArgumentException | IllegalStateException | com.google.gson.JsonParseException | UnsupportedOperationException ex) {
            diagnostics.record(requestId, provider, "IDENTITY", "INVALID_IDENTITY_RESPONSE", null, null);
            throw upstream();
        }
    }
    private ExternalIdentity exchangeChecked(Provider provider, String code, String requestId) {
        if (provider == Provider.WECOM) {
            JsonObject result = get("https://qyapi.weixin.qq.com/cgi-bin/auth/getuserinfo?access_token="
                    + encode(wecomAccessToken(requestId)) + "&code=" + encode(code), provider, "IDENTITY", requestId);
            String userId = string(result, "userid");
            if (userId == null) userId = string(result, "UserId");
            if (!validIdentifier(userId)) throw upstream();
            return new ExternalIdentity(provider, settings.wecom().corpId(), userId);
        }
        JsonObject result = get("https://api.weixin.qq.com/sns/oauth2/access_token?appid=" + encode(settings.wechat().appId())
                + "&secret=" + encode(settings.wechat().secret()) + "&code=" + encode(code) + "&grant_type=authorization_code", provider, "TOKEN_EXCHANGE", requestId);
        String openId = string(result, "openid");
        if (!validIdentifier(openId)) throw upstream();
        return new ExternalIdentity(provider, settings.wechat().appId(), openId);
    }
    synchronized String wecomJsTicket(String requestId) {
        if (wecomJsTicket != null && wecomJsTicket.expiresAt().isAfter(clock.instant())) return wecomJsTicket.value();
        if (!settings.configured(Provider.WECOM)) throw new ApiException(503, "PROVIDER_NOT_CONFIGURED", "企业微信尚未完成配置");
        JsonObject result = get("https://qyapi.weixin.qq.com/cgi-bin/get_jsapi_ticket?access_token="
                + encode(wecomAccessToken(requestId)), Provider.WECOM, "JS_TICKET", requestId);
        try {
            String value = string(result, "ticket");
            int expires = result.get("expires_in").getAsInt();
            if (value == null || value.isBlank() || value.length() > 512 || expires <= 0) throw upstream();
            wecomJsTicket = new CachedToken(value, clock.instant().plusSeconds(Math.max(1, Math.min(7200, expires) - 120)));
            return value;
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException | UnsupportedOperationException ex) { throw upstream(); }
    }
    private synchronized String wecomAccessToken(String requestId) {
        if (wecomToken != null && wecomToken.expiresAt().isAfter(clock.instant())) return wecomToken.value();
        JsonObject result = get("https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid=" + encode(settings.wecom().corpId())
                + "&corpsecret=" + encode(settings.wecom().secret()), Provider.WECOM, "APP_TOKEN", requestId);
        String value = string(result, "access_token");
        if (value == null || value.isBlank()) throw upstream();
        int expires = result.has("expires_in") ? result.get("expires_in").getAsInt() : 7200;
        wecomToken = new CachedToken(value, clock.instant().plusSeconds(Math.max(1, Math.min(7200, expires) - 120)));
        return value;
    }
    private JsonObject get(String url, Provider provider, String stage, String requestId) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                    .header("Accept", "application/json").GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200 || response.body().length() > 65536) {
                diagnostics.record(requestId, provider, stage, "HTTP_ERROR", response.statusCode(), null);
                throw upstream();
            }
            JsonObject result = JsonParser.parseString(response.body()).getAsJsonObject();
            Integer errorCode = result.has("errcode") ? result.get("errcode").getAsInt() : null;
            if (errorCode != null && errorCode != 0) {
                diagnostics.record(requestId, provider, stage, "PLATFORM_ERROR", response.statusCode(), errorCode);
                if (provider == Provider.WECOM && (errorCode == 40014 || errorCode == 42001)) wecomToken = null;
                throw upstream();
            }
            diagnostics.record(requestId, provider, stage, "RESPONSE_RECEIVED", response.statusCode(), errorCode);
            return result;
        } catch (InterruptedException ex) {
            diagnostics.record(requestId, provider, stage, "INTERRUPTED", null, null);
            Thread.currentThread().interrupt(); throw upstream();
        } catch (IOException | IllegalArgumentException | IllegalStateException | com.google.gson.JsonParseException | UnsupportedOperationException ex) {
            // 异常可能带请求 URL/凭据，不传播原文，不把 cause 写入日志。
            diagnostics.record(requestId, provider, stage, ex instanceof java.net.http.HttpTimeoutException ? "TIMEOUT" : "TRANSPORT_OR_RESPONSE_ERROR", null, null);
            throw upstream();
        }
    }
    private boolean validIdentifier(String value) { return value != null && !value.isBlank() && value.length() <= 256; }
    private String string(JsonObject value, String key) {
        return value.has(key) && !value.get(key).isJsonNull() ? value.get(key).getAsString() : null;
    }
    static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private ApiException upstream() { return new ApiException(502, "OAUTH_UPSTREAM_FAILED", "身份平台暂时无法完成验证，请重新登录或联系管理员"); }
}
