package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import org.springframework.stereotype.Service;

@Service
public class AuthService {
    static final String PRINCIPAL = "p0.principal";
    static final String CSRF = "p0.csrf";
    static final String CONTEXT = "p0.authContext";
    record SessionIdentity(Provider provider, String tenant, String externalId, String boundUserId, long permissionVersion) implements Serializable {
        SessionIdentity(Provider provider, String tenant, String externalId, String boundUserId) {
            this(provider, tenant, externalId, boundUserId, boundUserId == null ? 0 : 1);
        }
        @Override public String toString() { return "SessionIdentity[redacted]"; }
    }
    public record AuthContext(SessionIdentity identity, IdentityStore.User user) {}
    public record Me(boolean authenticated, boolean bound, String provider, String userId, String displayName, String role, String csrfToken) {}
    private final IdentityStore identities;
    public AuthService(IdentityStore identities) { this.identities = identities; }

    public AuthContext resolve(HttpServletRequest request, boolean required) {
        HttpSession session = request.getSession(false);
        Object stored = session == null ? null : session.getAttribute(PRINCIPAL);
        if (!(stored instanceof SessionIdentity identity)) {
            if (required) throw new ApiException(401, "AUTHENTICATION_REQUIRED", "请先通过企业微信或微信登录");
            return null;
        }
        IdentityStore.User user = identities.find(identity.provider(), identity.tenant(), identity.externalId());
        if (identity.boundUserId() != null && (user == null || !identity.boundUserId().equals(user.id()))) {
            session.invalidate(); throw new ApiException(401, "IDENTITY_REVOKED", "身份绑定已变更，请重新登录");
        }
        if (user != null && !"ACTIVE".equals(user.status())) {
            session.invalidate(); throw new ApiException(401, "ACCOUNT_DISABLED", "账号已停用，请联系管理员");
        }
        if (identity.boundUserId() != null && user != null && identity.permissionVersion() != user.permissionVersion()) {
            session.invalidate(); throw new ApiException(401, "PERMISSIONS_CHANGED", "权限已更新，请重新登录");
        }
        return new AuthContext(identity, user);
    }
    public void login(HttpServletRequest request, OAuthGateway.ExternalIdentity identity) {
        IdentityStore.User user = identities.bootstrapIfAllowed(identity.provider(), identity.tenant(), identity.externalId(), requestId(request));
        if (user != null && !"ACTIVE".equals(user.status())) throw new ApiException(401, "ACCOUNT_DISABLED", "账号已停用，请联系管理员");
        HttpSession session = request.getSession(true);
        request.changeSessionId();
        session.setAttribute(PRINCIPAL, new SessionIdentity(identity.provider(), identity.tenant(), identity.externalId(), user == null ? null : user.id(), user == null ? 0 : user.permissionVersion()));
        session.setAttribute(CSRF, Secrets.randomToken());
        session.removeAttribute("p0.oauthStates");
    }
    public Me me(HttpServletRequest request) {
        AuthContext context = resolve(request, true);
        IdentityStore.User user = context.user();
        return new Me(true, user != null, context.identity().provider().id(), user == null ? null : user.id(), user == null ? null : user.displayName(),
                user == null ? null : user.role(), (String) request.getSession(false).getAttribute(CSRF));
    }
    public AuthContext requireManagement(HttpServletRequest request) {
        AuthContext context = resolve(request, true);
        if (context.user() == null || context.identity().boundUserId() == null
                || !context.identity().boundUserId().equals(context.user().id())
                || !PersonnelRole.parse(context.user().role()).management())
            throw new ApiException(403, "PERSONNEL_MANAGEMENT_REQUIRED", "该操作需要已绑定的管理员账号");
        return context;
    }
    public void requireSuperAdmin(HttpServletRequest request) {
        AuthContext context = resolve(request, true);
        if (context.user() == null || context.identity().boundUserId() == null
                || !context.identity().boundUserId().equals(context.user().id())
                || !"SUPER_ADMIN".equals(context.user().role()))
            throw new ApiException(403, "SUPER_ADMIN_REQUIRED", "该操作需要已绑定的超级管理员账号");
    }
    public void requireCsrf(HttpServletRequest request) {
        resolve(request, true);
        String expected = (String) request.getSession(false).getAttribute(CSRF);
        String actual = request.getHeader("X-CSRF-Token");
        if (actual == null || actual.length() > 128 || !Secrets.equal(expected, actual))
            throw new ApiException(403, "CSRF_INVALID", "请求校验已过期，请刷新后重试");
    }
    public void markBound(HttpServletRequest request, String userId) {
        HttpSession session = request.getSession(false);
        SessionIdentity old = (SessionIdentity) session.getAttribute(PRINCIPAL);
        IdentityStore.User user = identities.find(old.provider(), old.tenant(), old.externalId());
        if (user == null || !user.id().equals(userId) || !"ACTIVE".equals(user.status()))
            throw new ApiException(401, "IDENTITY_REVOKED", "身份绑定已变更，请重新登录");
        request.changeSessionId();
        session.setAttribute(PRINCIPAL, new SessionIdentity(old.provider(), old.tenant(), old.externalId(), userId, user.permissionVersion()));
        session.setAttribute(CSRF, Secrets.randomToken());
    }
    static String requestId(HttpServletRequest request) { return (String) request.getAttribute("p0.requestId"); }
}
