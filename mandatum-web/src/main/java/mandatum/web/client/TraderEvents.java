package mandatum.web.client;

import java.net.http.HttpClient;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import mandatum.web.WebProperties;

import lombok.RequiredArgsConstructor;

// Follows the events of the traders that have a page open, one stream per token, shared by their pages
@Component
@RequiredArgsConstructor
public class TraderEvents {
    // The exchange does not take the token any more, e.g. because the user was disabled
    public record TokenRejected(String token) {}

    public interface Listener {
        // Something happened to the trader's orders, or the stream dropped or connected again
        void changed();

        // Each event, as the exchange sends it. The first is a Live one, with the id of the last event before
        void event(JsonNode event);
    }

    private final WebProperties properties;
    private final JsonMapper mapper;
    private final ApplicationEventPublisher events;
    private final HttpClient client = HttpClient.newHttpClient();
    private final Map<String, Followed> followed = new HashMap<>();

    private class Followed {
        final List<Listener> listeners = new CopyOnWriteArrayList<>();
        SseStream stream;
        // Null until the stream says it
        Long lastId;

        void changed() {
            listeners.forEach(Listener::changed);
        }

        synchronized void add(Listener listener) {
            if (lastId != null) listener.event(mapper.createObjectNode().put("type", "Live").put("id", lastId));
            listeners.add(listener);
        }

        synchronized void event(JsonNode event) {
            lastId = event.get("id").asLong();
            listeners.forEach(l -> l.event(event));
        }
    }

    public synchronized AutoCloseable follow(String token, Listener listener) {
        var f = followed.computeIfAbsent(token, this::start);
        f.add(listener);
        return () -> unfollow(token, f, listener);
    }

    private synchronized void unfollow(String token, Followed f, Listener listener) {
        f.listeners.remove(listener);
        if (f.listeners.isEmpty() && followed.remove(token, f)) f.stream.close();
    }

    private Followed start(String token) {
        var f = new Followed();
        // The Open events are the snapshot sent on connect, already covered by the connect itself
        f.stream = SseStream.follow(client, properties.resolve("/trader/events"), token, () -> events.publishEvent(new TokenRejected(token)), f::changed, f::changed, (type, data) -> {
                if (type.equals("Open")) return;
                f.event(mapper.readTree(data));
                if (!type.equals("Live")) f.changed();
            });
        return f;
    }
}
