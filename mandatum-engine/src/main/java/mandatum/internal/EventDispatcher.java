package mandatum.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

class EventDispatcher {
    private final List<BiConsumer<Instant, BookEvent>> bookListeners = new ArrayList<>();
    private final List<Consumer<ExchangeUpdate>> exchangeListeners = new ArrayList<>();

    void addBookListener(BiConsumer<Instant, BookEvent> listener) {
        bookListeners.add(listener);
    }

    void addExchangeListener(Consumer<ExchangeUpdate> listener) {
        exchangeListeners.add(listener);
    }

    void publish(Instant time, List<BookEvent> events) {
        for (var event : events) {
            for (var l : bookListeners) l.accept(time, event);
        }
    }

    void publish(ExchangeUpdate update) {
        for (var l : exchangeListeners) l.accept(update);
    }
}
