package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TencentOAuthGatewayTest {
    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test void jsTicketUsesFixedProxyClientCachesAndRefreshesBeforeExpiry() throws Exception {
        HttpClient http = mock(HttpClient.class);
        OAuthDiagnostics diagnostics = mock(OAuthDiagnostics.class);
        Clock clock = mock(Clock.class);
        var now = java.time.Instant.parse("2026-12-09T00:00:00Z");
        when(clock.instant()).thenReturn(now);
        List<HttpRequest> requests = new ArrayList<>();
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(invocation -> {
            HttpRequest request = invocation.getArgument(0); requests.add(request);
            HttpResponse response = mock(HttpResponse.class); when(response.statusCode()).thenReturn(200);
            when(response.body()).thenReturn(request.uri().getPath().endsWith("/gettoken")
                    ? "{\"errcode\":0,\"access_token\":\"private-test-token\",\"expires_in\":7200}"
                    : "{\"errcode\":0,\"ticket\":\"private-test-ticket\",\"expires_in\":7200}");
            return response;
        });
        var gateway = new TencentOAuthGateway(OAuthStateStoreTest.settings(), clock, diagnostics, http);
        assertEquals("private-test-ticket", gateway.wecomJsTicket(null));
        assertEquals("private-test-ticket", gateway.wecomJsTicket(null));
        assertEquals(2, requests.size());
        assertEquals("/cgi-bin/get_jsapi_ticket", requests.get(1).uri().getPath());
        assertEquals("qyapi.weixin.qq.com", requests.get(1).uri().getHost());
        assertEquals(java.time.Duration.ofSeconds(10), requests.get(1).timeout().orElseThrow());
        when(clock.instant()).thenReturn(now.plusSeconds(7081));
        gateway.wecomJsTicket(null); assertEquals(4, requests.size());
    }
    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test void jsTicketErrorsFailClosedAndDoNotReturnPlatformText() throws Exception {
        HttpClient http = mock(HttpClient.class);
        HttpResponse token = mock(HttpResponse.class), ticket = mock(HttpResponse.class);
        when(token.statusCode()).thenReturn(200); when(ticket.statusCode()).thenReturn(200);
        when(token.body()).thenReturn("{\"errcode\":0,\"access_token\":\"private-test-token\"}");
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(token, ticket, ticket, ticket);
        var gateway = new TencentOAuthGateway(OAuthStateStoreTest.settings(), Clock.systemUTC(), mock(OAuthDiagnostics.class), http);
        for (String body : new String[]{"{\"errcode\":60020,\"errmsg\":\"private-upstream-message\"}", "{\"ticket\":\"\",\"expires_in\":7200}", "{\"ticket\":\"private-test-ticket\"}"}) {
            when(ticket.body()).thenReturn(body);
            ApiException error = assertThrows(ApiException.class, () -> gateway.wecomJsTicket(null));
            assertEquals(502, error.status()); assertFalse(error.getMessage().contains("private")); assertNull(error.getCause());
        }
    }
    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test void tokenAndIdentityRequestsUseOnlyFixedHttpsHostsPathsAndBoundedTimeouts() throws Exception {
        HttpClient http = mock(HttpClient.class);
        OAuthDiagnostics diagnostics = mock(OAuthDiagnostics.class);
        List<HttpRequest> requests = new ArrayList<>();
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(invocation -> {
            HttpRequest request = invocation.getArgument(0);
            requests.add(request);
            HttpResponse response = mock(HttpResponse.class);
            when(response.statusCode()).thenReturn(200);
            String body = request.uri().getPath().endsWith("/gettoken")
                    ? "{\"errcode\":0,\"access_token\":\"test-only-token\",\"expires_in\":7200}"
                    : request.uri().getPath().endsWith("/getuserinfo") ? "{\"errcode\":0,\"userid\":\"real-protocol-user\"}"
                    : "{\"openid\":\"real-protocol-openid\",\"access_token\":\"test-only-token\"}";
            when(response.body()).thenReturn(body);
            return response;
        });
        var gateway = new TencentOAuthGateway(OAuthStateStoreTest.settings(), Clock.systemUTC(), diagnostics, http);
        assertEquals("real-protocol-user", gateway.exchange(Provider.WECOM, "code&redirect=https://attacker.invalid", null).externalId());
        assertEquals("real-protocol-openid", gateway.exchange(Provider.WECHAT, "code&redirect=https://attacker.invalid", null).externalId());
        assertEquals(3, requests.size());
        assertEquals(List.of("qyapi.weixin.qq.com", "qyapi.weixin.qq.com", "api.weixin.qq.com"), requests.stream().map(request -> request.uri().getHost()).toList());
        assertEquals(List.of("/cgi-bin/gettoken", "/cgi-bin/auth/getuserinfo", "/sns/oauth2/access_token"), requests.stream().map(request -> request.uri().getPath()).toList());
        for (HttpRequest request : requests) {
            URI uri = request.uri();
            assertEquals("https", uri.getScheme());
            assertEquals(-1, uri.getPort());
            assertNull(uri.getUserInfo());
            assertEquals("GET", request.method());
            assertEquals(java.time.Duration.ofSeconds(10), request.timeout().orElseThrow());
            assertFalse(uri.getRawQuery().contains("&redirect="));
        }
    }
    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test void upstreamErrorOnlyPersistsIntegerCodeAndNeverExposesResponseOrCause() throws Exception {
        HttpClient http = mock(HttpClient.class);
        HttpResponse response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"errcode\":40029,\"errmsg\":\"sensitive-code-token-must-not-escape\"}");
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        OAuthDiagnostics diagnostics = mock(OAuthDiagnostics.class);
        var gateway = new TencentOAuthGateway(OAuthStateStoreTest.settings(), Clock.systemUTC(), diagnostics, http);
        ApiException error = assertThrows(ApiException.class, () -> gateway.exchange(Provider.WECHAT, "test-only-code", "00000000-0000-0000-0000-000000000001"));
        assertEquals(502, error.status());
        assertEquals("OAUTH_UPSTREAM_FAILED", error.code());
        assertFalse(error.getMessage().contains("sensitive"));
        assertNull(error.getCause());
        verify(diagnostics).record("00000000-0000-0000-0000-000000000001", Provider.WECHAT, "TOKEN_EXCHANGE", "PLATFORM_ERROR", 200, 40029);
    }
    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test void timeoutAndMalformedJsonFailClosedWithSanitizedDiagnostics() throws Exception {
        HttpClient http = mock(HttpClient.class);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenThrow(new HttpTimeoutException("sensitive-request-url"));
        OAuthDiagnostics diagnostics = mock(OAuthDiagnostics.class);
        var gateway = new TencentOAuthGateway(OAuthStateStoreTest.settings(), Clock.systemUTC(), diagnostics, http);
        ApiException timeout = assertThrows(ApiException.class, () -> gateway.exchange(Provider.WECHAT, "test-only-code", null));
        assertEquals(502, timeout.status());
        assertFalse(timeout.getMessage().contains("sensitive"));
        verify(diagnostics).record(null, Provider.WECHAT, "TOKEN_EXCHANGE", "TIMEOUT", null, null);

        HttpResponse response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("<html>sensitive-upstream-error</html>");
        reset(http);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        assertEquals(502, assertThrows(ApiException.class, () -> gateway.exchange(Provider.WECHAT, "test-only-code", null)).status());
    }
}
