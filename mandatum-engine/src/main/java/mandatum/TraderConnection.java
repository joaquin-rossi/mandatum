package mandatum;

import java.util.function.Consumer;

// A participant can have several at once: they operate on the same orders and all get the same events
public interface TraderConnection extends AutoCloseable {
    EventSubscription subscribe(Consumer<TraderEvent> listener);

    SubmitResult submit(String symbol, Order order);

    boolean cancel(String symbol, long orderId);

    boolean reduce(String symbol, long orderId, long newQty);

    // Closes the connection and stops its subscriptions. Orders on the book are kept.
    void disconnect();

    @Override
    default void close() {
        disconnect();
    }
}
