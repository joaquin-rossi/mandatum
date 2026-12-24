package mandatum.web.client;

import java.net.http.HttpClient;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.stereotype.Component;

import mandatum.web.WebProperties;

import lombok.RequiredArgsConstructor;

// Follows the events of the traders that have a page open, one stream per token, shared by their pages
@Component
@RequiredArgsConstructor
public class TraderEvents {
    private final WebProperties properties;
    private final HttpClient client = HttpClient.newHttpClient();
    private final Map<String, Followed> followed = new HashMap<>();

    private static class Followed {
        final List<Runnable> listeners = new CopyOnWriteArrayList<>();
        SseStream stream;

        void changed() {
            listeners.forEach(Runnable::run);
        }
    }

    // onChange runs when something happens to the trader's orders, and when the stream drops or connects again
    public synchronized AutoCloseable follow(String token, Runnable onChange) {
        var f = followed.computeIfAbsent(token, this::start);
        f.listeners.add(onChange);
        return () -> unfollow(token, f, onChange);
    }

    private synchronized void unfollow(String token, Followed f, Runnable onChange) {
        f.listeners.remove(onChange);
        if (f.listeners.isEmpty() && followed.remove(token, f)) f.stream.close();
    }

    private Followed start(String token) {
        var f = new Followed();
        // The Open events, and the Live one after them, are the snapshot sent on connect, already covered by the connect itself
        f.stream = SseStream.follow(client, properties.resolve("/trader/events"), token, f::changed, f::changed, (type, data) -> {
                if (!type.equals("Open") && !type.equals("Live")) f.changed();
            });
        return f;
    }
}
