package mandatum;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import mandatum.internal.ExchangeFactory;

// With create() everything is in memory and lost at the end. With open(file) every operation is also recorded in
// a SQLite database, and opening it again restores the symbols and books; the history is looked up there. Operations
// return, and their events are sent, once they are on disk. An operation made from inside a listener is the exception: it returns right away.
public interface Exchange extends AutoCloseable {
    static Exchange create() {
        return ExchangeFactory.create();
    }

    static Exchange open(Path file) {
        return ExchangeFactory.open(file);
    }

    ExchangeAdmin admin();

    ExchangeHistory history();

    // In the order they were created
    List<String> symbols();

    TraderConnection connectTrader(String participant);

    EventSubscription subscribe(Consumer<ExchangeEvent> listener);

    EventSubscription subscribeSymbol(String symbol, Set<Class<? extends SymbolEvent>> types, Consumer<SymbolEvent> listener);

    default EventSubscription subscribeSymbol(String symbol, Consumer<SymbolEvent> listener) {
        return subscribeSymbol(symbol, Set.of(SymbolEvent.class), listener);
    }

    default <E extends SymbolEvent> EventSubscription subscribeSymbol(String symbol, Class<E> type, Consumer<? super E> listener) {
        return subscribeSymbol(symbol, Set.<Class<? extends SymbolEvent>>of(type), event -> listener.accept(type.cast(event)));
    }

    // Waits until everything is recorded; an exchange opened from a file accepts no more operations
    @Override
    void close();
}
