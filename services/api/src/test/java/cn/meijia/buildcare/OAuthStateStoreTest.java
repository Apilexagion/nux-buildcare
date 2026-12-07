package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

class OAuthStateStoreTest {
    private static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");
    static P0Settings settings() {
        return new P0Settings("development", "http://localhost", 300, "", 0,
                new P0Settings.Wecom("test-corp", "1000001", "test-only-secret", "exact-admin"),
                new P0Settings.Wechat("test-app", "test-only-secret"), new P0Settings.Wedrive(""));
    }
    @Test void stateIsBoundToBrowserAndCanOnlyBeConsumedOnce() {
        OAuthStateStore states = new OAuthStateStore(settings(), Clock.fixed(NOW, ZoneOffset.UTC));
        MockHttpSession owner = new MockHttpSession();
        String state = states.issue(owner, Provider.WECOM);
        assertEquals(64, state.length());
        assertTrue(state.matches("[a-zA-Z0-9]{64}"));
        assertThrows(ApiException.class, () -> states.consume(new MockHttpSession(), Provider.WECOM, state));
        states.consume(owner, Provider.WECOM, state);
        assertThrows(ApiException.class, () -> states.consume(owner, Provider.WECOM, state));
    }
    @Test void expiredAndCrossProviderStatesAreRejected() {
        MockHttpSession session = new MockHttpSession();
        String state = new OAuthStateStore(settings(), Clock.fixed(NOW, ZoneOffset.UTC)).issue(session, Provider.WECHAT);
        OAuthStateStore expired = new OAuthStateStore(settings(), Clock.fixed(NOW.plusSeconds(301), ZoneOffset.UTC));
        assertThrows(ApiException.class, () -> expired.consume(session, Provider.WECHAT, state));
        OAuthStateStore current = new OAuthStateStore(settings(), Clock.fixed(NOW, ZoneOffset.UTC));
        String second = current.issue(session, Provider.WECHAT);
        assertThrows(ApiException.class, () -> current.consume(session, Provider.WECOM, second));
        assertThrows(ApiException.class, () -> current.consume(session, Provider.WECHAT, second));
        assertThrows(ApiException.class, () -> current.consume(null, Provider.WECHAT, second));
    }
    @Test void reissuingAuthorizationInvalidatesPreviousState() {
        OAuthStateStore states = new OAuthStateStore(settings(), Clock.fixed(NOW, ZoneOffset.UTC));
        MockHttpSession session = new MockHttpSession();
        String old = states.issue(session, Provider.WECHAT);
        String next = states.issue(session, Provider.WECHAT);
        assertThrows(ApiException.class, () -> states.consume(session, Provider.WECHAT, old));
        states.consume(session, Provider.WECHAT, next);
    }
    @Test void unconfiguredProviderDoesNotIssueAuthorizationOrCreateASession() {
        P0Settings absent = new P0Settings("development", "", 300, "", 0,
                new P0Settings.Wecom("", "", "", ""), new P0Settings.Wechat("", ""), new P0Settings.Wedrive(""));
        AuthController controller = new AuthController(absent, null, null, null, null);
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        ApiException error = assertThrows(ApiException.class, () -> controller.authorize("wecom", request));
        assertEquals(503, error.status());
        assertNull(request.getSession(false));
        assertFalse(absent.configured(Provider.WECOM));
    }
    @Test void configurationToStringDoesNotExposeCredentials() {
        assertFalse(settings().toString().contains("test-only-secret"));
        assertFalse(settings().wecom().toString().contains("test-only-secret"));
        assertFalse(settings().wechat().toString().contains("test-only-secret"));
    }
}
