package mandatum.web.client;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

import lombok.extern.slf4j.Slf4j;

// Follows a server-sent events stream on a virtual thread, reconnecting when it drops, until closed.
// If its events have an id, it goes on after the last one.
@Slf4j
final class SseStream implements AutoCloseable {
    private static final Duration RETRY = Duration.ofSeconds(2);

    private final Thread thread;
    private volatile boolean closed;
    private volatile Stream<String> body;
    // Only used by the thread
    private String lastId;

    // token: null for what is public. onRejected: the token is not valid any more, and the stream ends. onConnect runs each time the stream (re)connects, before its first event; onDisconnect each time it drops or cannot connect
    private SseStream(HttpClient client, URI uri, String token, Runnable onRejected, Runnable onConnect, Runnable onDisconnect,
                      BiConsumer<String, String> onEvent) {
        thread = Thread.ofVirtual().name("sse " + uri.getPath()).unstarted(() -> {
            while (!closed) {
                try {
                    var request = HttpRequest.newBuilder(uri).header("Accept", "text/event-stream");
                    if (token != null) request.header("Authorization", MandatumClient.bearer(token));
                    if (lastId != null) request.header("Last-Event-ID", lastId);
                    var response = client.send(request.build(), HttpResponse.BodyHandlers.ofLines());
                    body = response.body();
                    if (closed) {
                        body.close();
                        return;
                    }
                    if (response.statusCode() == 200) {
                        onConnect.run();
                        read(response.body(), onEvent);
                    } else if (response.statusCode() == 401 && token != null) {
                        response.body().close();
                        onRejected.run();
                        return;
                    } else {
                        log.warn("{} answered {}", uri, response.statusCode());
                        response.body().close();
                        // It may be that event which is not there any more
                        lastId = null;
                    }
                } catch (IOException | RuntimeException e) {
                    if (!closed) log.debug("{} disconnected: {}", uri, e.toString());
                } catch (InterruptedException e) {
                    return;
                }
                if (closed) return;
                onDisconnect.run();
                try {
                    Thread.sleep(RETRY);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
    }

    static SseStream follow(HttpClient client, URI uri, Runnable onConnect, Runnable onDisconnect, BiConsumer<String, String> onEvent) {
        return follow(client, uri, null, null, onConnect, onDisconnect, onEvent);
    }

    static SseStream follow(HttpClient client, URI uri, String token, Runnable onRejected, Runnable onConnect, Runnable onDisconnect,
                            BiConsumer<String, String> onEvent) {
        var stream = new SseStream(client, uri, token, onRejected, onConnect, onDisconnect, onEvent);
        stream.thread.start();
        return stream;
    }

    @Override
    public void close() {
        closed = true;
        var current = body;
        if (current != null) current.close();
        thread.interrupt();
    }

    private void read(Stream<String> body, BiConsumer<String, String> onEvent) {
        var event = new String[2];
        var data = new StringBuilder();
        body.forEach(line -> {
            if (line.isEmpty()) {
                if (event[0] != null && !data.isEmpty()) {
                    onEvent.accept(event[0], data.toString());
                }
                if (event[1] != null) lastId = event[1];
                event[0] = event[1] = null;
                data.setLength(0);
            } else if (line.startsWith("event:")) {
                event[0] = line.substring("event:".length()).strip();
            } else if (line.startsWith("id:")) {
                event[1] = line.substring("id:".length()).strip();
            } else if (line.startsWith("data:")) {
                var value = line.substring("data:".length());
                data.append(value.startsWith(" ") ? value.substring(1) : value);
            }
        });
    }
}
