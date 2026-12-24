package mandatum.internal;

import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongConsumer;

import mandatum.ExchangeHistory;

import lombok.RequiredArgsConstructor;

// Nothing is kept after the end. It has no thread: whoever waits runs what is queued
class MemoryJournal implements Journal {
    @RequiredArgsConstructor
    private static class Item {
        final Entry entry;
        final LongConsumer then;
        final CompletableFuture<Void> done = new CompletableFuture<>();
    }

    private final MemoryHistory history = new MemoryHistory();
    private final Queue<Item> queue = new ConcurrentLinkedQueue<>();
    private final ReentrantLock running = new ReentrantLock();

    @Override
    public State recovered() {
        return State.EMPTY;
    }

    @Override
    public ExchangeHistory history() {
        return history;
    }

    @Override
    public CompletableFuture<Void> append(Entry entry, LongConsumer then) {
        var item = new Item(entry, then);
        queue.add(item);
        return item.done;
    }

    @Override
    public void await(CompletableFuture<Void> done) {
        if (running.isHeldByCurrentThread()) return;
        running.lock();
        try {
            for (var item = queue.poll(); item != null; item = queue.poll()) run(item);
        } finally {
            running.unlock();
        }
    }

    private void run(Item item) {
        long lastSeq = history.lastSeq();
        if (item.entry != null) {
            for (var event : item.entry.events()) history.add(item.entry.time(), event);
        }
        item.then.accept(lastSeq);
        item.done.complete(null);
    }

    @Override
    public void check() {}

    @Override
    public void close() {}
}
