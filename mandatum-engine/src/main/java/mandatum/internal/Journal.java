package mandatum.internal;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongConsumer;

import mandatum.ExchangeHistory;

// Records what happens in the exchange, so it can go on after a restart. Nothing is made
// known before it is recorded: what follows each entry (telling the listeners) runs afterwards.
interface Journal extends AutoCloseable {
    // The events of one operation, which are recovered all together or not at all; or a change to the exchange or a symbol, null if there is none
    record Entry(Instant time, ExchangeUpdate update, List<BookEvent> events) {}

    // What the exchange needs to go on: its status, the symbols and open orders, each in their original order, the prices of the last
    // trades, and the next ids
    record State(ExchangeUpdate.ExchangeStatus exchange, List<ExchangeUpdate.SymbolCreated> symbols, Map<String, Long> lastPrices, List<BookEvent.Opened> openOrders,
                 long nextOrderId, long nextTradeId) {
        static final State EMPTY = new State(new ExchangeUpdate.ExchangeStatus(false, null), List.of(), Map.of(), List.of(), 0, 0);
    }

    State recovered();

    // Includes each entry before what follows it runs
    ExchangeHistory history();

    // Does not wait. The actions run one at a time in the order of the calls, each once its entry
    // is recorded; the result completes after that. A null entry only takes its place in the order.
    // then: gets the id of the last event recorded before the entry; those of the entry go on from there.
    CompletableFuture<Void> append(Entry entry, LongConsumer then);

    // Must be called without holding any lock. Fails if it could not be recorded. From an action, it does not wait.
    void await(CompletableFuture<Void> done);

    void check();

    @Override
    void close();
}
