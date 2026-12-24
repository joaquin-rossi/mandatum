package mandatum.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

// Tells everything to everyone, in order. Called by one thread at a time
class EventDispatcher {
    interface BookListener {
        // seq: that of the event in the history
        void accept(long seq, Instant time, BookEvent event);
    }

    private final List<BookListener> bookListeners = new ArrayList<>();
    private final List<Consumer<ExchangeUpdate>> exchangeListeners = new ArrayList<>();

    void addBookListener(BookListener listener) {
        bookListeners.add(listener);
    }

    void addExchangeListener(Consumer<ExchangeUpdate> listener) {
        exchangeListeners.add(listener);
    }

    // lastSeq: that of the last event before them
    void publish(long lastSeq, Instant time, List<BookEvent> events) {
        long seq = lastSeq;
        for (var event : events) {
            if (HistoryTables.includes(event)) seq++;
            for (var l : bookListeners) l.accept(seq, time, event);
        }
    }

    void publish(ExchangeUpdate update) {
        for (var l : exchangeListeners) l.accept(update);
    }
}
