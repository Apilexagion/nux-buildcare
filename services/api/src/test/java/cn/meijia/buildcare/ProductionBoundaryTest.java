package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

class ProductionBoundaryTest {
    private P0Settings settings(String environment, String url, String proxyHost, int proxyPort) {
        return new P0Settings(environment, url, 300, proxyHost, proxyPort,
                new P0Settings.Wecom("", "", "", ""), new P0Settings.Wechat("", ""), new P0Settings.Wedrive(""));
    }
    @Test void productionRefusesMissingOrNonPublicOrNonHttpsOrigin() {
        for (String url : List.of("", "http://gczg.mmjai.cn", "https://localhost", "https://127.0.0.1", "https://10.0.0.2",
                "https://[::1]", "https://service.internal", "https://service.local", "https://example.com", "https://tenant.test",
                "https://gczg.mmjai.cn/path", "https://gczg.mmjai.cn?key=value", "https://user:password@gczg.mmjai.cn", "https://gczg.mmjai.cn:0")) {
            P0Settings invalid = settings("production", url, "egress", 3128);
            assertFalse(invalid.publicUrlConfigured(), "应拒绝非公网HTTPS源");
            assertThrows(IllegalStateException.class, invalid::validateNetworkConfiguration);
            assertThrows(IllegalStateException.class, () -> TencentOAuthGateway.createClient(invalid));
        }
    }
    @Test void productionRequiresCompleteProxyAndNeverBuildsDirectClient() {
        for (P0Settings invalid : List.of(settings("production", "https://gczg.mmjai.cn", "", 0),
                settings("production", "https://gczg.mmjai.cn", "", 3128),
                settings("production", "https://gczg.mmjai.cn", "egress", 0),
                settings("production", "https://gczg.mmjai.cn", "egress", 65536),
                settings("production", "https://gczg.mmjai.cn", "http://egress", 3128),
                settings("production", "https://gczg.mmjai.cn", "127.0.0.999", 3128),
                settings("production", "https://gczg.mmjai.cn", "-egress", 3128),
                settings("production", "https://gczg.mmjai.cn", " egress", 3128))) {
            assertThrows(IllegalStateException.class, invalid::validateNetworkConfiguration);
            assertThrows(IllegalStateException.class, () -> TencentOAuthGateway.createClient(invalid));
        }
        P0Settings valid = settings("production", "https://gczg.mmjai.cn", "127.0.0.1", 3128);
        HttpClient client = TencentOAuthGateway.createClient(valid);
        assertEquals(HttpClient.Redirect.NEVER, client.followRedirects());
        assertEquals(Duration.ofSeconds(3), client.connectTimeout().orElseThrow());
        assertEquals("HTTPS", client.sslParameters().getEndpointIdentificationAlgorithm());
        for (String destination : List.of("https://qyapi.weixin.qq.com/cgi-bin/gettoken", "https://api.weixin.qq.com/sns/oauth2/access_token")) {
            List<Proxy> proxies = client.proxy().orElseThrow().select(URI.create(destination));
            assertEquals(1, proxies.size());
            assertEquals(Proxy.Type.HTTP, proxies.get(0).type());
            assertEquals(new InetSocketAddress("127.0.0.1", 3128), proxies.get(0).address());
            assertFalse(proxies.contains(Proxy.NO_PROXY));
        }
    }
    @Test void invalidProductionSettingsFailSpringStartupAndSecureCookieIsMandatory() {
        new ApplicationContextRunner().withUserConfiguration(RuntimeConfiguration.class)
                .withBean(P0Settings.class, () -> settings("production", "", "egress", 3128))
                .run(context -> assertNotNull(context.getStartupFailure()));
        new ApplicationContextRunner().withUserConfiguration(RuntimeConfiguration.class)
                .withBean(P0Settings.class, () -> settings("production", "https://gczg.mmjai.cn", "egress", 3128))
                .withPropertyValues("server.servlet.session.cookie.secure=false")
                .run(context -> assertNotNull(context.getStartupFailure()));
        new ApplicationContextRunner().withUserConfiguration(RuntimeConfiguration.class)
                .withBean(P0Settings.class, () -> settings("production", "https://gczg.mmjai.cn", "egress", 3128))
                .withPropertyValues("server.servlet.session.cookie.secure=true")
                .run(context -> assertNull(context.getStartupFailure()));
    }
    @Test void developmentCanBeExplicitlyLocalButPartialProxyAndUnknownEnvironmentFailClosed() {
        settings("development", "http://localhost:15173", "", 0).validateNetworkConfiguration();
        assertThrows(IllegalStateException.class, settings("development", "http://localhost", "egress", 0)::validateNetworkConfiguration);
        assertThrows(IllegalStateException.class, settings("prod", "https://gczg.mmjai.cn", "egress", 3128)::validateNetworkConfiguration);
        assertThrows(IllegalStateException.class, settings(null, "https://gczg.mmjai.cn", "egress", 3128)::validateNetworkConfiguration);
        RuntimeConfiguration runtime = new RuntimeConfiguration();
        assertThrows(IllegalStateException.class, () -> runtime.productionSessionGuard(
                settings("production", "https://gczg.mmjai.cn", "egress", 3128), new MockEnvironment().withProperty("server.servlet.session.cookie.secure", "false")));
    }
}
