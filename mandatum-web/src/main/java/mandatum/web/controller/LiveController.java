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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import tools.jackson.databind.JsonNode;

import jakarta.annotation.PostConstruct;

import mandatum.web.WebSessions;
import mandatum.web.WebUser;
import mandatum.web.client.MandatumClient;
import mandatum.web.client.MarketData;
import mandatum.web.client.OrderNotices;
import mandatum.web.client.TraderEvents;
import mandatum.web.view.Format;

import lombok.RequiredArgsConstructor;

// Tells open pages when what they show changed, so they reload it. Topics: market, symbols,
// symbol:<symbol>, trader, and notices, to be told what happens to the trader's orders.
@RestController
@RequiredArgsConstructor
public class LiveController {
    // Then the browser connects again, which renews the session and checks it is still valid
    private static final Duration MAX_OPEN = Duration.ofMinutes(5);
    // A closed page is noticed only when writing to it; until then it keeps its trader's stream from the exchange
    private static final Duration HEARTBEAT = Duration.ofSeconds(30);
    // Between two notices to a page: nobody reads faster, and in a busy market each one is a reload
    private static final Duration MIN_INTERVAL = Duration.ofMillis(250);
    // Between notices of orders, and for the parts of an operation to be in the same one
    private static final Duration NOTICE_INTERVAL = Duration.ofSeconds(1), MANY_INTERVAL = Duration.ofSeconds(10), GATHER = Duration.ofMillis(100);

    private final MarketData market;
    private final TraderEvents traders;
    private final MandatumClient client;
    private final Format format;
    private final Set<Page> pages = ConcurrentHashMap.newKeySet();
    private Thread heartbeat;

    @PostConstruct
    void start() {
        market.onChange(symbol -> pages.forEach(p -> p.marketChanged(symbol)));
        market.onSymbolsChange(() -> pages.forEach(Page::symbolsChanged));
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

    // after, or the header when the browser connects again: the last event of the trader that the page knows about
    @GetMapping(path = "/live", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter live(@RequestParam(defaultValue = "") Set<String> topics, @RequestParam(required = false) Long after,
                           @RequestHeader(name = "Last-Event-ID", required = false) Long lastEventId, @AuthenticationPrincipal WebUser user) throws IOException {
        var open = Duration.between(Instant.now(), user.getTokenExpiresAt()).plusSeconds(1);
        var emitter = new SseEmitter(Math.clamp(open.toMillis(), 1000, MAX_OPEN.toMillis()));
        var page = new Page(emitter, user.getToken(), topics);
        emitter.onCompletion(page::close);
        emitter.onError(e -> page.close());
        emitter.onTimeout(emitter::complete);

        emitter.send(SseEmitter.event().reconnectTime(1000).comment("open"));
        pages.add(page);
        if (user.isTrader() && (topics.contains("trader") || topics.contains("notices"))) {
            page.closeWith(traders.follow(user.getToken(), page));
            if (topics.contains("notices")) page.startNotices(lastEventId != null ? lastEventId : after);
        }
        return emitter;
    }

    private class Page implements TraderEvents.Listener {
        private final SseEmitter emitter;
        private final String token;
        private final Set<String> topics;
        private final AtomicBoolean queued = new AtomicBoolean();
        private volatile long lastSent = System.nanoTime() - MIN_INTERVAL.toNanos();
        private List<AutoCloseable> onClose = new ArrayList<>();
        private final OrderNotices notices = new OrderNotices(format::unit);
        // Those that arrive while the ones before them are being read
        private List<JsonNode> early = new ArrayList<>();
        private Long lastEvent;
        private boolean telling;
        private long nextNotice = System.nanoTime();

        Page(SseEmitter emitter, String token, Set<String> topics) {
            this.emitter = emitter;
            this.token = token;
            this.topics = topics;
        }

        @Override
        public void changed() {
            if (topics.contains("trader")) reload();
        }

        @Override
        public synchronized void event(JsonNode event) {
            if (!topics.contains("notices")) return;
            if (early != null) early.add(event);
            else add(event);
        }

        // after: null to start now
        void startNotices(Long after) {
            Thread.startVirtualThread(() -> {
                List<JsonNode> missed = List.of();
                try {
                    if (after != null) missed = client.eventsAfter(token, after);
                } catch (RuntimeException e) {
                    // It is not there any more, or the exchange is down
                }
                synchronized (this) {
                    missed.forEach(this::add);
                    early.forEach(this::add);
                    early = null;
                }
            });
        }

        private void add(JsonNode event) {
            long id = event.get("id").asLong();
            boolean first = lastEvent == null;
            if (!first && id <= lastEvent) return;
            lastEvent = id;
            if (!event.get("type").asString().equals("Live")) notices.add(event);
            if (!telling && (first || !notices.isEmpty())) {
                telling = true;
                Thread.startVirtualThread(this::tell);
            }
        }

        // With what happened meanwhile. It also tells where the page's next connection goes on from
        private void tell() {
            try {
                Thread.sleep(Duration.ofNanos(Math.max(nextNotice - System.nanoTime(), GATHER.toNanos())));
                List<OrderNotices.Notice> told;
                long id;
                synchronized (this) {
                    told = notices.take();
                    id = lastEvent;
                    boolean many = told.stream().anyMatch(n -> n.orderId() == null);
                    nextNotice = System.nanoTime() + (many ? MANY_INTERVAL : NOTICE_INTERVAL).toNanos();
                    telling = false;
                }
                emitter.send(SseEmitter.event().name("orders").id(String.valueOf(id)).data(told, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException | InterruptedException e) {
                close();
            }
        }

        void marketChanged(String symbol) {
            if (symbol == null || topics.contains("market") || topics.contains("symbol:" + symbol)) reload();
        }

        void symbolsChanged() {
            if (topics.contains("symbols")) reload();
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
        void reload() {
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
