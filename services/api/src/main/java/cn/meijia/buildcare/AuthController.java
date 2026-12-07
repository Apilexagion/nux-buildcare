package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class AuthController {
    private final P0Settings settings;
    private final OAuthStateStore states;
    private final OAuthGateway gateway;
    private final AuthService auth;
    private final InviteService invites;
    public AuthController(P0Settings settings, OAuthStateStore states, OAuthGateway gateway, AuthService auth, InviteService invites) {
        this.settings = settings; this.states = states; this.gateway = gateway; this.auth = auth; this.invites = invites;
    }
    @GetMapping("/me") public AuthService.Me me(HttpServletRequest request) { return auth.me(request); }

    @GetMapping("/auth/{provider}/authorize")
    public Map<String, String> authorize(@PathVariable String provider, HttpServletRequest request) {
        Provider source = Provider.parse(provider);
        if (!settings.configured(source)) throw new ApiException(503, "PROVIDER_NOT_CONFIGURED", "身份来源尚未完成配置");
        String state = states.issue(request.getSession(true), source);
        String appId = source == Provider.WECOM ? settings.wecom().corpId() : settings.wechat().appId();
        String url = "https://open.weixin.qq.com/connect/oauth2/authorize?appid=" + TencentOAuthGateway.encode(appId)
                + "&redirect_uri=" + TencentOAuthGateway.encode(settings.callbackUrl(source))
                + "&response_type=code&scope=snsapi_base&state=" + TencentOAuthGateway.encode(state)
                + (source == Provider.WECOM ? "&agentid=" + TencentOAuthGateway.encode(settings.wecom().agentId()) : "")
                + "#wechat_redirect";
        return Map.of("authorizationUrl", url);
    }
    @GetMapping("/auth/{provider}/callback")
    public ResponseEntity<Void> callback(@PathVariable String provider, @RequestParam String code, @RequestParam String state, HttpServletRequest request) {
        Provider source = Provider.parse(provider);
        if (!settings.configured(source)) throw new ApiException(503, "PROVIDER_NOT_CONFIGURED", "身份来源尚未完成配置");
        states.consume(request.getSession(false), source, state);
        auth.login(request, gateway.exchange(source, code, AuthService.requestId(request)));
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create("/auth/result")).build();
    }
    public record ConsumeRequest(String token, String verificationCode) {}
    @PostMapping("/invites/consume")
    public AuthService.Me consume(@RequestBody ConsumeRequest body, HttpServletRequest request) {
        auth.requireCsrf(request);
        AuthService.AuthContext context = auth.resolve(request, true);
        String userId = invites.consume(context, body.token(), body.verificationCode(), AuthService.requestId(request));
        auth.markBound(request, userId);
        return auth.me(request);
    }
    @PostMapping("/auth/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        auth.requireCsrf(request); request.getSession(false).invalidate();
        return ResponseEntity.noContent().build();
    }
}
