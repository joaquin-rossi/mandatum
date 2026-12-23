package mandatum.internal;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import mandatum.ExchangeEvent;

class EventExchangeView implements Consumer<ExchangeUpdate> {
    private final List<Listener<ExchangeEvent>> listeners = new CopyOnWriteArrayList<>();

    Listener<ExchangeEvent> listener(Consumer<ExchangeEvent> consumer) {
        return new Listener<>(consumer, listeners);
    }

    // symbols: the ones whose creation was already notified
    void start(Listener<ExchangeEvent> listener, Collection<String> symbols) {
        listeners.add(listener);
        for (var symbol : symbols) {
            listener.send(new ExchangeEvent.SymbolCreated(symbol));
        }
    }

    @Override
    public void accept(ExchangeUpdate update) {
        switch (update) {
            case ExchangeUpdate.SymbolCreated u -> deliver(new ExchangeEvent.SymbolCreated(u.symbol()));
            default -> {}
        }
    }

    private void deliver(ExchangeEvent event) {
        for (var listener : listeners) {
            listener.send(event);
        }
    }
}
