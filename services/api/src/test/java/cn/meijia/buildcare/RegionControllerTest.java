package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class RegionControllerTest {
    private final IdentityStore store = mock(IdentityStore.class);
    private final RegionController controller = new RegionController(new AuthService(store), new RegionCatalog());
    private MockHttpServletRequest session(String bound, long version) {
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute(AuthService.PRINCIPAL, new AuthService.SessionIdentity(Provider.WECOM, "fixture", "external", bound, version));
        return request;
    }
    @Test void anonymousAndUnboundCannotReadCatalog() {
        assertEquals(401, assertThrows(ApiException.class, () -> controller.regions(new MockHttpServletRequest())).status());
        assertEquals(403, assertThrows(ApiException.class, () -> controller.regions(session(null, 0))).status());
    }
    @Test void allSevenActiveBoundRolesCanReadOfflineCatalog() {
        for (var role : PersonnelRole.values()) {
            when(store.find(Provider.WECOM, "fixture", "external")).thenReturn(new IdentityStore.User("u", "用户", role.name(), "ACTIVE", 3));
            assertEquals(34, controller.regions(session("u", 3)).provinces().size());
        }
    }
    @Test void disabledRevokedAndStalePermissionSessionsCannotReadCatalog() {
        when(store.find(Provider.WECOM, "fixture", "external")).thenReturn(new IdentityStore.User("u", "用户", "ADMIN", "DISABLED", 3));
        assertEquals(401, assertThrows(ApiException.class, () -> controller.regions(session("u", 3))).status());
        when(store.find(Provider.WECOM, "fixture", "external")).thenReturn(new IdentityStore.User("u", "用户", "ADMIN", "ACTIVE", 4));
        assertEquals("PERMISSIONS_CHANGED", assertThrows(ApiException.class, () -> controller.regions(session("u", 3))).code());
        assertEquals("IDENTITY_REVOKED", assertThrows(ApiException.class, () -> controller.regions(session("different-user", 4))).code());
    }
}
