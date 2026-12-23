package mandatum.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

class EventDispatcher {
    private final List<Consumer<BookEvent>> bookListeners = new ArrayList<>();
    private final List<Consumer<ExchangeUpdate>> exchangeListeners = new ArrayList<>();

    void addBookListener(Consumer<BookEvent> listener) {
        bookListeners.add(listener);
    }

    void addExchangeListener(Consumer<ExchangeUpdate> listener) {
        exchangeListeners.add(listener);
    }

    void publish(List<BookEvent> events) {
        for (var event : events) {
            for (var l : bookListeners) l.accept(event);
        }
    }

    void publish(ExchangeUpdate update) {
        for (var l : exchangeListeners) l.accept(update);
    }
}
