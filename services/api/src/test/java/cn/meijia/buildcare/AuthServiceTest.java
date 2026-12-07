package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

class AuthServiceTest {
    @Test void everyRequestRechecksDisabledAndRevokedUsers() {
        IdentityStore identities = mock(IdentityStore.class);
        AuthService auth = new AuthService(identities);
        MockHttpServletRequest request = loggedInRequest();
        MockHttpSession session = (MockHttpSession) request.getSession(false);
        when(identities.find(Provider.WECOM, "corp", "member")).thenReturn(new IdentityStore.User("user", "成员", "ADMIN", "DISABLED"));
        ApiException disabled = assertThrows(ApiException.class, () -> auth.me(request));
        assertEquals("ACCOUNT_DISABLED", disabled.code());
        assertTrue(session.isInvalid());
        MockHttpServletRequest revokedRequest = loggedInRequest();
        when(identities.find(Provider.WECOM, "corp", "member")).thenReturn(null);
        assertEquals("IDENTITY_REVOKED", assertThrows(ApiException.class, () -> auth.me(revokedRequest)).code());
        verify(identities, times(2)).find(Provider.WECOM, "corp", "member");
    }
    @Test void csrfIsRequiredEvenForAnUnboundOAuthSession() {
        IdentityStore identities = mock(IdentityStore.class);
        AuthService auth = new AuthService(identities);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.getSession(true).setAttribute(AuthService.PRINCIPAL, new AuthService.SessionIdentity(Provider.WECHAT, "app", "openid", null));
        request.getSession().setAttribute(AuthService.CSRF, "expected-test-csrf");
        assertEquals("CSRF_INVALID", assertThrows(ApiException.class, () -> auth.requireCsrf(request)).code());
        request.addHeader("X-CSRF-Token", "expected-test-csrf");
        auth.requireCsrf(request);
        assertFalse(auth.me(request).bound());
    }
    @Test void changedPermissionVersionInvalidatesSessionEvenIfCurrentRoleIsStillAllowed() {
        IdentityStore identities = mock(IdentityStore.class);
        AuthService auth = new AuthService(identities);
        MockHttpServletRequest request = loggedInRequest();
        MockHttpSession session = (MockHttpSession) request.getSession(false);
        when(identities.find(Provider.WECOM, "corp", "member")).thenReturn(new IdentityStore.User("user", "成员", "ADMIN", "ACTIVE", 2));
        assertEquals("PERMISSIONS_CHANGED", assertThrows(ApiException.class, () -> auth.me(request)).code());
        assertTrue(session.isInvalid());
    }
    private MockHttpServletRequest loggedInRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.getSession(true).setAttribute(AuthService.PRINCIPAL, new AuthService.SessionIdentity(Provider.WECOM, "corp", "member", "user"));
        request.getSession().setAttribute(AuthService.CSRF, "test-csrf");
        return request;
    }
}
