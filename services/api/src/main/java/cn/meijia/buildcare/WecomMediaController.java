package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** P0真机验证专用；不提供任意URL签名或上传能力。 */
@RestController
public class WecomMediaController {
    private final P0Settings settings;
    private final TencentOAuthGateway gateway;
    private final AuthService auth;
    private final Clock clock;
    public record Config(String appId, long timestamp, String nonceStr, String signature, List<String> jsApiList) {}
    public WecomMediaController(P0Settings settings, TencentOAuthGateway gateway, AuthService auth, Clock clock) {
        this.settings = settings; this.gateway = gateway; this.auth = auth; this.clock = clock;
    }
    @GetMapping("/api/v1/p0/media/wecom-config")
    public Config config(@RequestParam String url, HttpServletRequest request) {
        auth.requireSuperAdmin(request);
        var context = auth.resolve(request, true);
        if (context.identity().provider() != Provider.WECOM)
            throw new ApiException(403, "WECOM_SESSION_REQUIRED", "请在企业微信中登录后选择相册");
        validateUrl(url);
        String ticket = gateway.wecomJsTicket(AuthService.requestId(request));
        String nonce = Secrets.randomToken();
        long timestamp = clock.instant().getEpochSecond();
        return new Config(settings.wecom().corpId(), timestamp, nonce, sign(ticket, nonce, timestamp, url),
                List.of("chooseImage", "getLocalImgData"));
    }
    void validateUrl(String url) {
        try {
            if (url == null || url.length() > 512 || !settings.publicUrlConfigured()) throw new IllegalArgumentException();
            URI base = URI.create(settings.publicBaseUrl()), target = URI.create(url);
            if (!base.getScheme().equals(target.getScheme()) || !base.getRawAuthority().equals(target.getRawAuthority())
                    || target.getRawQuery() != null || target.getRawFragment() != null
                    || !List.of("/p0/media", "/p0", "/auth/result").contains(target.getRawPath())) throw new IllegalArgumentException();
        } catch (IllegalArgumentException ex) {
            throw new ApiException(400, "MEDIA_URL_INVALID", "请重新打开照片验证页后重试");
        }
    }
    static String sign(String ticket, String nonce, long timestamp, String url) {
        String text = "jsapi_ticket=" + ticket + "&noncestr=" + nonce + "&timestamp=" + timestamp + "&url=" + url;
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-1 unavailable"); }
    }
}
