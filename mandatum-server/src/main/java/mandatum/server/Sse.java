package mandatum.server;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import mandatum.EventSubscription;
import mandatum.server.token.TokenAuthentication;
import mandatum.server.token.Tokens;

import lombok.RequiredArgsConstructor;

// Bridges a library subscription to an SSE stream: the subscription is disconnected
// when the client goes away or a send fails. A stream opened with a token ends with it.
public final class Sse<E> implements Consumer<E> {
    @Component
    @RequiredArgsConstructor
    public static class Streams {
        private final Tokens tokens;

        public <E> SseEmitter open(Authentication authentication, Function<Sse<E>, EventSubscription> subscribe) {
            return open(authentication, event -> SseEmitter.event().name(event.getClass().getSimpleName()).data(event), subscribe);
        }

        public <E> SseEmitter open(Authentication authentication, Function<E, SseEmitter.SseEventBuilder> format, Function<Sse<E>, EventSubscription> subscribe) {
            var sse = new Sse<E>(format);
            sse.open();
            sse.closeWith(subscribe.apply(sse)::disconnect);
            if (authentication instanceof TokenAuthentication t) {
                // In another thread: ending the response may wait for a slow client
                sse.closeWith(tokens.onEnd(t.token().id(), () -> Thread.startVirtualThread(sse::end)));
            }
            return sse.emitter;
        }
    }

    private final Function<E, SseEmitter.SseEventBuilder> format;
    private final SseEmitter emitter = new SseEmitter(0L);
    private final Outbox<E> outbox = new Outbox<>(this::send, this::end);
    // What to undo when it closes; null once closed
    private List<Runnable> onClose = new ArrayList<>();

    private Sse(Function<E, SseEmitter.SseEventBuilder> format) {
        this.format = format;
        emitter.onCompletion(this::close);
        emitter.onTimeout(this::close);
        emitter.onError(e -> close());
    }

    // Otherwise the response starts with the first event, and the client cannot tell it is connected until then
    private void open() {
        try {
            emitter.send(SseEmitter.event().comment("open"));
        } catch (IOException e) {
            close();
        }
    }

    @Override
    public void accept(E event) {
        outbox.add(event);
    }

    private void send(E event) throws IOException {
        emitter.send(format.apply(event));
    }

    public Consumer<E> waitingHere() {
        return outbox.waitingHere();
    }

    // Runs the action right away if the client went away meanwhile
    private void closeWith(Runnable action) {
        synchronized (this) {
            if (onClose != null) {
                onClose.add(action);
                return;
            }
        }
        action.run();
    }

    private void close() {
        List<Runnable> actions;
        synchronized (this) {
            if (onClose == null) return;
            actions = onClose;
            onClose = null;
        }
        outbox.close();
        actions.forEach(Runnable::run);
    }

    // Ends the response too, so the client notices and can connect again
    public void end() {
        close();
        emitter.complete();
    }
}
