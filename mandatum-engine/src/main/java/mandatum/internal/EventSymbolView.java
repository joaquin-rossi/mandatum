package mandatum.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import mandatum.Side;
import mandatum.CancelReason;
import mandatum.EventSubscription;
import mandatum.SymbolEvent;

class EventSymbolView implements BiConsumer<Instant, BookEvent> {
    record Subscribing(EventSubscription subscription, Runnable start) {}

    private static final class TypedListener extends Listener<SymbolEvent> {
        private final Set<Class<? extends SymbolEvent>> types;

        TypedListener(Set<Class<? extends SymbolEvent>> types, Consumer<SymbolEvent> consumer, List<TypedListener> registry) {
            super(consumer, registry);
            this.types = Set.copyOf(types);
        }

        boolean wants(Class<? extends SymbolEvent> type) {
            return types.stream().anyMatch(t -> t.isAssignableFrom(type));
        }
    }

    private final Map<String, List<TypedListener>> listeners = new ConcurrentHashMap<>();
    private final Map<String, SymbolEvent.TopOfBook> tops = new ConcurrentHashMap<>();

    // Must be called holding the book's lock. The snapshot is the book as it is now, so the returned
    // action has to run after the events of the operations already made and before the next ones.
    Subscribing subscribe(Book book, Set<Class<? extends SymbolEvent>> types, Consumer<SymbolEvent> consumer) {
        var symbol = book.symbol();
        var registry = listeners.computeIfAbsent(symbol, s -> new CopyOnWriteArrayList<>());
        var listener = new TypedListener(types, consumer, registry);

        var snapshot = new ArrayList<SymbolEvent>();
        if (listener.wants(SymbolEvent.TopOfBook.class)) {
            var top = new SymbolEvent.TopOfBook(symbol, book.top(Side.BUY), book.top(Side.SELL));
            if (top.bid() != null || top.ask() != null) {
                snapshot.add(top);
            }
        }
        if (listener.wants(SymbolEvent.LevelUpdated.class)) {
            for (var side : Side.values()) {
                for (var level : book.depth(side)) {
                    snapshot.add(new SymbolEvent.LevelUpdated(symbol, side, level.price(), level.qty()));
                }
            }
        }
        if (listener.wants(SymbolEvent.OrderAdded.class)) {
            for (var r : book.restingOrders()) {
                snapshot.add(added(r));
            }
        }
        return new Subscribing(listener, () -> {
            registry.add(listener);
            snapshot.forEach(listener::send);
        });
    }

    @Override
    public void accept(Instant time, BookEvent event) {
        switch (event) {
            case BookEvent.Matched e -> matched(time, e);
            case BookEvent.Rested e -> deliver(added(e));
            case BookEvent.Reduced e -> deliver(new SymbolEvent.OrderModified(e.symbol(), e.orderId(), e.remaining()));
            // It was not on the book
            case BookEvent.Canceled e when e.reason() == CancelReason.CANNOT_MAKE -> {}
            case BookEvent.Canceled e -> deliver(new SymbolEvent.OrderDeleted(e.symbol(), e.orderId()));
            case BookEvent.LevelChanged e -> levelChanged(e);
            default -> {}
        }
    }

    private void matched(Instant time, BookEvent.Matched e) {
        deliver(new SymbolEvent.Trade(e.symbol(), e.tradeId(), e.fill(), e.takerSide(), time));

        var book = e.maker();
        deliver(new SymbolEvent.OrderExecuted(e.symbol(), book.orderId(), e.tradeId(), e.fill(), book.remaining()));
    }

    private void levelChanged(BookEvent.LevelChanged e) {
        deliver(new SymbolEvent.LevelUpdated(e.symbol(), e.side(), e.price(), e.qty()));

        var top = new SymbolEvent.TopOfBook(e.symbol(), e.bestBid(), e.bestAsk());
        if (!Objects.equals(tops.put(e.symbol(), top), top)) {
            deliver(top);
        }
    }

    private static SymbolEvent.OrderAdded added(BookEvent.Rested r) {
        return new SymbolEvent.OrderAdded(r.symbol(), r.orderId(), r.side(), r.order());
    }

    private void deliver(SymbolEvent event) {
        for (var listener : listeners.getOrDefault(event.symbol(), List.of())) {
            if (listener.wants(event.getClass())) {
                listener.send(event);
            }
        }
    }
}
