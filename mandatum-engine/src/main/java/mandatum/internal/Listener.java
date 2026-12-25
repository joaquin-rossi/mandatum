package mandatum.internal;

import java.util.Collection;
import java.util.function.Consumer;

import mandatum.EventSubscription;

import lombok.RequiredArgsConstructor;

// Equality is by identity, so the same consumer can be subscribed twice.
@RequiredArgsConstructor
class Listener<E> implements EventSubscription {
    private final Consumer<? super E> consumer;
    private final Collection<? extends Listener<E>> registry;
    private volatile boolean active = true;

    void send(E event) {
        if (!active) return;
        try {
            consumer.accept(event);
        } catch (RuntimeException e) {
            // The others have to get it too
        }
    }

    @Override
    public void disconnect() {
        active = false;
        registry.remove(this);
    }
}
