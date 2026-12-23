package mandatum.internal;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import mandatum.ExchangeHistory;

// Records what happens in the exchange, so it can go on after a restart. Nothing is made
// known before it is recorded: what follows each entry (telling the listeners) runs afterwards.
interface Journal extends AutoCloseable {
    // The events of one operation, which are recovered all together or not at all
    record Entry(Instant time, String createdSymbol, List<BookEvent> events) {}

    // What the exchange needs to go on: the symbols and open orders, each in their original order, and the next ids
    record State(List<String> symbols, List<BookEvent.Rested> openOrders, long nextOrderId, long nextTradeId) {
        static final State EMPTY = new State(List.of(), List.of(), 0, 0);
    }

    // The state when it was opened
    State recovered();

    // Includes each entry before what follows it runs
    ExchangeHistory history();

    // Does not wait. The actions run one at a time in the order of the calls, each once its entry
    // is recorded; the result completes after that. A null entry only takes its place in the order.
    CompletableFuture<Void> append(Entry entry, Runnable then);

    // Must be called without holding any lock. Fails if it could not be recorded.
    void await(CompletableFuture<Void> done);

    // Fails when entries can no longer be recorded
    void check();

    @Override
    void close();
}
