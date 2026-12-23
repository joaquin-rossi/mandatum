package mandatum.web.client;

import java.net.http.HttpClient;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import mandatum.web.WebProperties;
import mandatum.web.WebUser;

import lombok.RequiredArgsConstructor;

// mandatum-server allows one trader connection per participant, so web sessions of the same
// user share it. It is closed when the last of those web sessions ends.
@Component
@RequiredArgsConstructor
public class TraderSessions {
    private final WebProperties properties;
    private final JsonMapper mapper;
    private final HttpClient client = HttpClient.newHttpClient();
    private final Map<String, TraderSession> byParticipant = new HashMap<>();
    // By participant: each web session and when its token expires
    private final Map<String, Map<String, Instant>> webSessions = new HashMap<>();

    public synchronized TraderSession of(WebUser user, String webSessionId) {
        var name = user.getName();
        var session = byParticipant.get(name);
        if (session == null || !session.isOpen()) {
            session = TraderSession.connect(client, properties.resolveWebSocket("/trader"), name,
                MandatumClient.bearer(user.getToken()), mapper);
            byParticipant.put(name, session);
        }
        // Abandoned web sessions do not tell that they ended
        webSessions.values().forEach(sessions -> sessions.values().removeIf(Instant.now()::isAfter));
        webSessions.computeIfAbsent(name, n -> new HashMap<>()).put(webSessionId, user.getTokenExpiresAt());
        return session;
    }

    public synchronized void webSessionEnded(WebUser user, String webSessionId) {
        var name = user.getName();
        var sessions = webSessions.get(name);
        if (sessions == null) return;

        sessions.remove(webSessionId);
        if (sessions.isEmpty()) {
            webSessions.remove(name);
            var session = byParticipant.remove(name);
            if (session != null) session.close();
        }
    }
}
