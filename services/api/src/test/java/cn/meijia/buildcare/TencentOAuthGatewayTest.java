package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import org.junit.jupiter.api.Test;

class TencentOAuthGatewayTest {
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
