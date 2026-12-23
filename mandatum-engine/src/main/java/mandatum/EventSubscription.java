package mandatum;

public interface EventSubscription extends AutoCloseable {
    // An event already being delivered may still arrive.
    void disconnect();

    @Override
    default void close() {
        disconnect();
    }
}
