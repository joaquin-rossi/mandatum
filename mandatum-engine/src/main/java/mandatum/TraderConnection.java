package mandatum;

import java.util.function.Consumer;

public interface TraderConnection extends AutoCloseable {
    EventSubscription subscribe(Consumer<TraderEvent> listener);

    long submit(String symbol, Order order);

    boolean cancel(String symbol, long orderId);

    boolean reduce(String symbol, long orderId, long newQty);

    // Closes the connection: its subscriptions stop and the participant can connect again.
    // Orders on the book are kept.
    void disconnect();

    @Override
    default void close() {
        disconnect();
    }
}
