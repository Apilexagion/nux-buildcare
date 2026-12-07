package cn.meijia.buildcare;

import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class OAuthStateStore {
    private static final String ATTRIBUTE = "p0.oauthStates";
    private final P0Settings settings;
    private final Clock clock;
    public OAuthStateStore(P0Settings settings, Clock clock) { this.settings = settings; this.clock = clock; }
    record Pending(Provider provider, Instant expiresAt) implements Serializable {}
    public String issue(HttpSession session, Provider provider) {
        synchronized (session) {
            Map<String, Pending> states = states(session);
            states.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(clock.instant()));
            // 同一浏览器最多保留每来源一次待完成授权，避免无限累积。
            states.entrySet().removeIf(entry -> entry.getValue().provider() == provider);
            String raw = Secrets.randomState();
            states.put(Secrets.hash(raw), new Pending(provider, clock.instant().plusSeconds(Math.min(600, Math.max(30, settings.oauthStateTtlSeconds())))));
            return raw;
        }
    }
    public void consume(HttpSession session, Provider provider, String raw) {
        if (session == null || raw == null || raw.length() > 128) invalid();
        synchronized (session) {
            Pending pending = states(session).remove(Secrets.hash(raw));
            if (pending == null || pending.provider() != provider || !pending.expiresAt().isAfter(clock.instant())) invalid();
        }
    }
    @SuppressWarnings("unchecked")
    private Map<String, Pending> states(HttpSession session) {
        Object value = session.getAttribute(ATTRIBUTE);
        if (value instanceof Map<?, ?>) return (Map<String, Pending>) value;
        Map<String, Pending> result = new HashMap<>(); session.setAttribute(ATTRIBUTE, result); return result;
    }
    private void invalid() { throw new ApiException(400, "OAUTH_STATE_INVALID", "授权状态已过期或不属于当前浏览器，请重新登录"); }
}
