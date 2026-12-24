package mandatum.internal;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import mandatum.Order;
import mandatum.SubmitResult;
import mandatum.TraderConnection;
import mandatum.TraderEvent;
import mandatum.EventSubscription;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
class TraderConnectionImpl implements TraderConnection {
    // pendingSymbols: books whose snapshot was not sent yet; their live events are skipped until then
    private static final class TraderListener extends Listener<TraderEvent> {
        private final Set<String> pendingSymbols;

        TraderListener(Consumer<TraderEvent> consumer, Set<String> pendingSymbols, List<TraderListener> registry) {
            super(consumer, registry);
            this.pendingSymbols = pendingSymbols;
        }
    }

    private final ExchangeImpl exchange;
    @Getter
    private final String participant;
    private final List<TraderListener> listeners = new CopyOnWriteArrayList<>();
    private volatile boolean closed;

    @Override
    public EventSubscription subscribe(Consumer<TraderEvent> consumer) {
        checkOpen();
        List<Book> books;
        Set<String> pending = ConcurrentHashMap.newKeySet();
        var listener = new TraderListener(consumer, pending, listeners);

        // Holding the exchange lock, so a book created meanwhile is either in the snapshot or fully live
        synchronized (exchange) {
            books = exchange.books();
            for (var book : books) {
                pending.add(book.symbol());
            }
            listeners.add(listener);
        }

        for (var book : books) {
            exchange.await(startListening(listener, book));
        }
        return listener;
    }

    // Sends the open orders in their place among the book's events, then lets those through
    private CompletableFuture<Void> startListening(TraderListener listener, Book book) {
        synchronized (book) {
            var open = book.restingOrders().stream().filter(r -> r.participant().equals(participant)).toList();
            return exchange.inOrder(() -> {
                for (var r : open) {
                    listener.send(new TraderEvent.Open(r.symbol(), r.orderId(), r.side(), r.order(), r.expiresAt()));
                }
                listener.pendingSymbols.remove(book.symbol());
            });
        }
    }

    @Override
    public SubmitResult submit(String symbol, Order order) {
        checkOpen();
        return exchange.submit(participant, symbol, order);
    }

    @Override
    public boolean cancel(String symbol, long orderId) {
        checkOpen();
        return exchange.cancel(participant, symbol, orderId);
    }

    @Override
    public List<Long> cancelAll() {
        checkOpen();
        return exchange.cancelAll(participant);
    }

    @Override
    public List<Long> cancelAll(String symbol) {
        checkOpen();
        return exchange.cancelAll(participant, symbol);
    }

    @Override
    public boolean reduce(String symbol, long orderId, long newQty) {
        checkOpen();
        return exchange.reduce(participant, symbol, orderId, newQty);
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

    void deliver(TraderEvent event) {
        for (var listener : listeners) {
            if (!listener.pendingSymbols.contains(event.symbol())) {
                listener.send(event);
            }
        }
    }
}
