package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class WecomMediaControllerTest {
    private final P0Settings settings = OAuthStateStoreTest.settings();
    private final IdentityStore identities = mock(IdentityStore.class);
    private final AuthService auth = new AuthService(identities);
    private final TencentOAuthGateway gateway = mock(TencentOAuthGateway.class);
    private final WecomMediaController controller = new WecomMediaController(settings, gateway, auth,
            Clock.fixed(Instant.ofEpochSecond(1414587457), ZoneOffset.UTC));
    private MockHttpServletRequest request(Provider provider, String role) {
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute(AuthService.PRINCIPAL, new AuthService.SessionIdentity(provider, "corp", "external", "user"));
        when(identities.find(provider, "corp", "external")).thenReturn(new IdentityStore.User("user", "测试", role, "ACTIVE"));
        return request;
    }
    @Test void anonymousAndNonAdminCannotRequestTicketsOrSignatures() {
        assertEquals(401, assertThrows(ApiException.class, () -> controller.config("http://localhost/p0/media", new MockHttpServletRequest())).status());
        assertEquals(403, assertThrows(ApiException.class, () -> controller.config("http://localhost/p0/media", request(Provider.WECOM, "ADMIN"))).status());
        assertEquals(403, assertThrows(ApiException.class, () -> controller.config("http://localhost/p0/media", request(Provider.WECHAT, "SUPER_ADMIN"))).status());
        verifyNoInteractions(gateway);
    }
    @Test void foreignMalformedQueryAndFragmentUrlsAreRejectedBeforePlatformCall() {
        for (String url : new String[]{"https://attacker.invalid/p0/media", "http://localhost.evil/p0/media", "http://user@localhost/p0/media", "http://localhost:80/p0/media", "http://localhost/p0/media?a=1", "http://localhost/p0/media#x", "http://localhost/admin/users", "http://localhost/p0/%6dedia", "/p0/media", "::bad"})
            assertEquals("MEDIA_URL_INVALID", assertThrows(ApiException.class, () -> controller.config(url, request(Provider.WECOM, "SUPER_ADMIN"))).code(), url);
        verifyNoInteractions(gateway);
    }
    @Test void signatureExposesOnlyPublicConfigAndExactAllowedApis() {
        when(gateway.wecomJsTicket(null)).thenReturn("private-test-ticket");
        var result = controller.config("http://localhost/p0/media", request(Provider.WECOM, "SUPER_ADMIN"));
        assertEquals(1414587457, result.timestamp());
        assertEquals(settings.wecom().corpId(), result.appId());
        assertEquals(java.util.List.of("chooseImage", "getLocalImgData"), result.jsApiList());
        assertEquals(WecomMediaController.sign("private-test-ticket", result.nonceStr(), result.timestamp(), "http://localhost/p0/media"), result.signature());
        assertFalse(result.toString().contains("ticket"));
        for (String path : new String[]{"/p0", "/auth/result"}) controller.validateUrl("http://localhost" + path);
    }
    @Test void officialSignatureExampleMatchesWithoutUrlEncoding() {
        assertEquals("0f9de62fce790f9a083d5c99e95740ceb90c27ed", WecomMediaController.sign(
            "sM4AOVdWfPE4DxkXGEs8VMCPGGVi4C3VM0P37wVUCFvkVAy_90u5h9nbSlYy3-Sl-HhTdfl2fzFy1AOcHKP7qg",
            "Wm3WZYTPz0wzccnW", 1414587457, "http://mp.weixin.qq.com?params=value"));
    }
}
