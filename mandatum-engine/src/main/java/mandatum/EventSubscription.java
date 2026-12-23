package mandatum;

public interface EventSubscription extends AutoCloseable {
    // Stops delivering events to the listener. An event already being delivered may still arrive.
    void disconnect();

    @Override
    default void close() {
        disconnect();
    }
}
