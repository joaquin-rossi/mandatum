package mandatum.internal;

import java.util.concurrent.CompletableFuture;

import mandatum.ExchangeHistory;

// Nothing is kept after the end: everything runs at once, in the caller's thread
class MemoryJournal implements Journal {
    private final MemoryHistory history = new MemoryHistory();

    @Override
    public State recovered() {
        return State.EMPTY;
    }

    @Override
    public ExchangeHistory history() {
        return history;
    }

    @Override
    public CompletableFuture<Void> append(Entry entry, Runnable then) {
        if (entry != null) {
            for (var event : entry.events()) history.add(entry.time(), event);
        }
        then.run();
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public void await(CompletableFuture<Void> done) {}

    @Override
    public void check() {}

    @Override
    public void close() {}
}
