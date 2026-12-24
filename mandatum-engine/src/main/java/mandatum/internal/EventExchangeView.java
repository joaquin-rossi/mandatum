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
    void start(Listener<ExchangeEvent> listener, ExchangeUpdate.ExchangeStatus status, Collection<ExchangeUpdate.SymbolCreated> symbols) {
        listeners.add(listener);
        listener.send(event(status));
        for (var s : symbols) {
            listener.send(new ExchangeEvent.SymbolCreated(s.symbol(), s.decimals(), s.currency(), s.paused()));
        }
    }

    @Override
    public void accept(ExchangeUpdate update) {
        switch (update) {
            case ExchangeUpdate.SymbolCreated u -> deliver(new ExchangeEvent.SymbolCreated(u.symbol(), u.decimals(), u.currency(), u.paused()));
            case ExchangeUpdate.DecimalsChanged u -> deliver(new ExchangeEvent.DecimalsChanged(u.symbol(), u.decimals()));
            case ExchangeUpdate.CurrencyChanged u -> deliver(new ExchangeEvent.CurrencyChanged(u.symbol(), u.currency()));
            case ExchangeUpdate.ExchangeStatus u -> deliver(event(u));
            case ExchangeUpdate.PausedChanged u -> deliver(new ExchangeEvent.PausedChanged(u.symbol(), u.paused()));
            default -> {}
        }
    }

    private static ExchangeEvent event(ExchangeUpdate.ExchangeStatus status) {
        return new ExchangeEvent.ExchangeStatus(status.paused(), status.announcement());
    }

    private void deliver(ExchangeEvent event) {
        for (var listener : listeners) {
            listener.send(event);
        }
    }
}
