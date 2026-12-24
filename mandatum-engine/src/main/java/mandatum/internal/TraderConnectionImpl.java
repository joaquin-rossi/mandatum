package mandatum.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import mandatum.CancelReason;
import mandatum.Order;
import mandatum.SubmitResult;
import mandatum.TraderConnection;
import mandatum.TraderEvent;
import mandatum.TraderUpdate;
import mandatum.EventSubscription;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
class TraderConnectionImpl implements TraderConnection {
    private static final int PAGE = 500;

    private final ExchangeImpl exchange;
    @Getter
    private final String participant;
    private final List<Listener<TraderUpdate>> listeners = new CopyOnWriteArrayList<>();
    private volatile boolean closed;

    @Override
    public EventSubscription follow(Long after, Consumer<TraderUpdate> consumer) {
        checkOpen();
        var listener = new Listener<TraderUpdate>(consumer, listeners);
        if (after == null) {
            CompletableFuture<Void> started;
            // Holding every book, for the open orders to be those of a single moment
            synchronized (exchange) {
                started = start(listener, exchange.books(), new ArrayList<>());
            }
            exchange.await(started);
            return listener;
        }

        // Most of them from here, and in the order of the events only those that happened meanwhile
        long last = sendMissing(listener, after, Long.MAX_VALUE);
        var failure = new AtomicReference<RuntimeException>();
        exchange.await(exchange.inOrder(seq -> {
            try {
                sendMissing(listener, last, seq);
                goLive(listener, seq);
            } catch (RuntimeException e) {
                failure.set(e);
            }
        }));
        if (failure.get() != null) throw failure.get();
        return listener;
    }

    private CompletableFuture<Void> start(Listener<TraderUpdate> listener, List<Book> books, List<BookEvent.Opened> open) {
        if (books.isEmpty()) {
            return exchange.inOrder(seq -> {
                for (var o : open) listener.send(new TraderUpdate(null, null, new TraderEvent.Open(o.symbol(), o.orderId(), o.order())));
                goLive(listener, seq);
            });
        }
        synchronized (books.getFirst()) {
            open.addAll(books.getFirst().openOrders(participant));
            return start(listener, books.subList(1, books.size()), open);
        }
    }

    private void goLive(Listener<TraderUpdate> listener, long seq) {
        listener.send(new TraderUpdate(seq, null, null));
        listeners.add(listener);
    }

    // Returns the id of the last one
    private long sendMissing(Listener<TraderUpdate> listener, long after, long until) {
        long last = after;
        while (!closed) {
            var page = exchange.history().eventsAfter(participant, last, PAGE);
            for (var change : page) {
                if (change.id() > until) return last;
                listener.send(new TraderUpdate(change.id(), change.time(), change.event()));
                last = change.id();
            }
            if (page.size() < PAGE) break;
        }
        return last;
    }

    @Override
    public SubmitResult submit(String symbol, Order order) {
        checkOpen();
        return exchange.submit(participant, symbol, order);
    }

    @Override
    public boolean cancel(String symbol, long orderId) {
        checkOpen();
        return exchange.cancel(participant, symbol, orderId, CancelReason.REQUESTED);
    }

    @Override
    public List<Long> cancelAll() {
        checkOpen();
        return exchange.cancelAll(participant, CancelReason.REQUESTED);
    }

    @Override
    public List<Long> cancelAll(String symbol) {
        checkOpen();
        return exchange.cancelAll(participant, symbol, CancelReason.REQUESTED);
    }

    @Override
    public boolean reduce(String symbol, long orderId, long newQty) {
        checkOpen();
        return exchange.reduce(participant, symbol, orderId, newQty);
    }

    @Override
    public SubmitResult replace(String symbol, long orderId, Long newQty, Long newPrice) {
        checkOpen();
        return exchange.replace(participant, symbol, orderId, newQty, newPrice);
    }

    @Override
    public void disconnect() {
        if (closed) return;
        closed = true;
        for (var listener : listeners) {
            listener.disconnect();
        }
        exchange.disconnectTrader(this);
    }

    private void checkOpen() {
        if (closed) throw new IllegalStateException("Connection closed: " + participant);
    }

    void deliver(TraderUpdate update) {
        for (var listener : listeners) listener.send(update);
    }
}
