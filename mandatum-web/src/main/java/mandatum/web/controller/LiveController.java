package mandatum.web.controller;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import jakarta.annotation.PostConstruct;

import mandatum.web.WebSessions;
import mandatum.web.WebUser;
import mandatum.web.client.MarketData;
import mandatum.web.client.TraderEvents;

import lombok.RequiredArgsConstructor;

// Tells open pages when what they show changed, so they reload it. Topics: market, symbol:<symbol>, trader.
@RestController
@RequiredArgsConstructor
public class LiveController {
    // Then the browser connects again, which renews the session and checks it is still valid
    private static final Duration MAX_OPEN = Duration.ofMinutes(5);
    // A closed page is noticed only when writing to it; until then it keeps its trader's stream from the exchange
    private static final Duration HEARTBEAT = Duration.ofSeconds(30);
    // Between two notices to a page: nobody reads faster, and in a busy market each one is a reload
    private static final Duration MIN_INTERVAL = Duration.ofMillis(250);

    private final MarketData market;
    private final TraderEvents traders;
    private final Set<Page> pages = ConcurrentHashMap.newKeySet();
    private Thread heartbeat;

    @PostConstruct
    void start() {
        market.onChange(symbol -> pages.forEach(p -> p.marketChanged(symbol)));
        heartbeat = Thread.ofVirtual().name("live heartbeat").start(() -> {
            try {
                while (true) {
                    Thread.sleep(HEARTBEAT);
                    pages.forEach(Page::heartbeat);
                }
            } catch (InterruptedException e) {
                // Stopping
            }
        });
    }

    // Otherwise the graceful shutdown waits for them; ended, the browsers connect to the next instance
    @EventListener(ContextClosedEvent.class)
    void stop() {
        heartbeat.interrupt();
        pages.forEach(p -> p.emitter.complete());
    }

    // The browser connects again and, without a session, goes to the login
    @EventListener
    void sessionEnded(WebSessions.Ended ended) {
        pages.stream().filter(p -> ended.token().equals(p.token)).forEach(p -> p.emitter.complete());
    }

    @GetMapping(path = "/live", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter live(@RequestParam(defaultValue = "") Set<String> topics, @AuthenticationPrincipal WebUser user) throws IOException {
        // Without a session, only the availability: what the login shows
        var open = user == null ? MAX_OPEN : Duration.between(Instant.now(), user.getTokenExpiresAt()).plusSeconds(1);
        var emitter = new SseEmitter(Math.clamp(open.toMillis(), 1000, MAX_OPEN.toMillis()));
        var page = new Page(emitter, user == null ? null : user.getToken(), user == null ? Set.of() : topics);
        emitter.onCompletion(page::close);
        emitter.onError(e -> page.close());
        emitter.onTimeout(emitter::complete);

        emitter.send(SseEmitter.event().reconnectTime(1000).comment("open"));
        pages.add(page);
        if (topics.contains("trader") && user != null && user.isTrader()) page.closeWith(traders.follow(user.getToken(), page::changed));
        return emitter;
    }

    private class Page {
        private final SseEmitter emitter;
        private final String token;
        private final Set<String> topics;
        private final AtomicBoolean queued = new AtomicBoolean();
        private volatile long lastSent = System.nanoTime() - MIN_INTERVAL.toNanos();
        private List<AutoCloseable> onClose = new ArrayList<>();

        Page(SseEmitter emitter, String token, Set<String> topics) {
            this.emitter = emitter;
            this.token = token;
            this.topics = topics;
        }

        void marketChanged(String symbol) {
            if (symbol == null || topics.contains("market") || topics.contains("symbol:" + symbol)) changed();
        }

        void heartbeat() {
            Thread.startVirtualThread(() -> {
                try {
                    emitter.send(SseEmitter.event().comment(""));
                } catch (IOException | IllegalStateException e) {
                    close();
                }
            });
        }

        // Several changes before the send are told once; the page reloads everything anyway.
        // In another thread, as a slow browser would hold up the events from the exchange.
        void changed() {
            if (queued.getAndSet(true)) return;
            Thread.startVirtualThread(() -> {
                try {
                    Thread.sleep(Duration.ofNanos(lastSent + MIN_INTERVAL.toNanos() - System.nanoTime()));
                    lastSent = System.nanoTime();
                    queued.set(false);
                    emitter.send(SseEmitter.event().data("changed"));
                } catch (IOException | IllegalStateException | InterruptedException e) {
                    close();
                }
            });
        }

        // Runs it right away if the page is already gone
        void closeWith(AutoCloseable action) {
            synchronized (this) {
                if (onClose != null) {
                    onClose.add(action);
                    return;
                }
            }
            closeQuietly(action);
        }

        void close() {
            List<AutoCloseable> actions;
            synchronized (this) {
                if (onClose == null) return;
                actions = onClose;
                onClose = null;
            }
            pages.remove(this);
            actions.forEach(Page::closeQuietly);
        }

        private static void closeQuietly(AutoCloseable action) {
            try {
                action.close();
            } catch (Exception e) {
                // Nothing left to do
            }
        }
    }
}
