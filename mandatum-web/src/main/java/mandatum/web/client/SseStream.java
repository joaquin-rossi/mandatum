package mandatum.web.client;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import lombok.extern.slf4j.Slf4j;

// Follows a server-sent events stream on a virtual thread, reconnecting when it drops.
@Slf4j
final class SseStream {
    private static final Duration RETRY = Duration.ofSeconds(2);

    private SseStream() {}

    // onConnect runs each time the stream (re)connects, before its first event; onDisconnect each time it drops or cannot connect
    static void follow(HttpClient client, URI uri, Supplier<String> authorization, Runnable onConnect, Runnable onDisconnect,
                       BiConsumer<String, String> onEvent) {
        Thread.ofVirtual().name("sse " + uri.getPath()).start(() -> {
            while (true) {
                try {
                    var request = HttpRequest.newBuilder(uri)
                        .header("Authorization", authorization.get())
                        .header("Accept", "text/event-stream")
                        .build();
                    var response = client.send(request, HttpResponse.BodyHandlers.ofLines());
                    if (response.statusCode() == 200) {
                        onConnect.run();
                        read(response, onEvent);
                    } else {
                        log.warn("{} answered {}", uri, response.statusCode());
                        response.body().close();
                    }
                } catch (IOException | RuntimeException e) {
                    log.debug("{} disconnected: {}", uri, e.toString());
                } catch (InterruptedException e) {
                    return;
                }
                onDisconnect.run();
                try {
                    Thread.sleep(RETRY);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
    }

    private static void read(HttpResponse<java.util.stream.Stream<String>> response, BiConsumer<String, String> onEvent) {
        var event = new String[1];
        var data = new StringBuilder();
        response.body().forEach(line -> {
            if (line.isEmpty()) {
                if (event[0] != null && !data.isEmpty()) {
                    onEvent.accept(event[0], data.toString());
                }
                event[0] = null;
                data.setLength(0);
            } else if (line.startsWith("event:")) {
                event[0] = line.substring("event:".length()).strip();
            } else if (line.startsWith("data:")) {
                var value = line.substring("data:".length());
                data.append(value.startsWith(" ") ? value.substring(1) : value);
            }
        });
    }
}
