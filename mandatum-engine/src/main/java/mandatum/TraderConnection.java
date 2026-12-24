package mandatum;

import java.util.List;
import java.util.function.Consumer;

// A participant can have several at once: they operate on the same orders and all get the same events
public interface TraderConnection extends AutoCloseable {
    // Sends an Open event per open order, and then what happens
    default EventSubscription subscribe(Consumer<TraderEvent> listener) {
        return follow(null, u -> {
            if (u.event() != null) listener.accept(u.event());
        });
    }

    // after: the id of the last event received, to go on from there instead of starting with the open orders; -1 for
    // every event. Those that are missing are sent from the calling thread, except for the last ones, so there the
    // listener can wait for a slow client.
    // Fails if there is no such event (IllegalArgumentException) or its day was deleted (HistoryGoneException).
    EventSubscription follow(Long after, Consumer<TraderUpdate> listener);

    SubmitResult submit(String symbol, Order order);

    boolean cancel(String symbol, long orderId);

    // In every symbol, or in one. Returns the canceled orders
    List<Long> cancelAll();

    List<Long> cancelAll(String symbol);

    // Keeps its priority
    boolean reduce(String symbol, long orderId, long newQty);

    // qty: what it is left with; null for what does not change. If only the qty changes and is lower, it is the same as
    // reducing it. Otherwise it enters again, keeping its id: it may trade, and goes behind the others at its price.
    // If it is rejected it stays as it was.
    SubmitResult replace(String symbol, long orderId, Long newQty, Long newPrice);

    // Orders on the book are kept.
    void disconnect();

    @Override
    default void close() {
        disconnect();
    }
}
