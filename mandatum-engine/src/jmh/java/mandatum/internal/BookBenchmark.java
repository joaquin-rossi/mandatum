package mandatum.internal;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import mandatum.CancelReason;
import mandatum.Order;
import mandatum.PriceQty;
import mandatum.Side;

// Only the matching, with one thread and nothing recorded. Between the operations the book stays as it was, with
// 1000 orders on each side in 100 prices
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class BookBenchmark {
    private static final Instant NOW = Instant.EPOCH;
    private static final long MID = 10_000;

    private final AtomicLong tradeIds = new AtomicLong();
    private final CompletableFuture<Void> recorded = CompletableFuture.completedFuture(null);
    private Book book;
    private long nextOrderId;

    @Setup
    public void fill() {
        book = new Book("SPY", tradeIds::getAndIncrement, () -> false, events -> recorded);
        for (int i = 0; i < 1000; i++) {
            submit("maker", Side.BUY, MID - 10 - i % 100, 1000);
            submit("maker", Side.SELL, MID + 10 + i % 100, 1000);
        }
    }

    private Book.Submission submit(String owner, Side side, long price, long qty) {
        return book.submit(owner, nextOrderId++, new Order(side, new PriceQty(price, qty)), NOW);
    }

    // An order that stays on the book, and its cancellation
    @Benchmark
    @OperationsPerInvocation(2)
    public Object cancel() {
        long id = nextOrderId;
        submit("alice", Side.BUY, MID - 50, 1);
        return book.cancel("alice", id, CancelReason.REQUESTED);
    }

    // An order that stays on the book, and another that trades with it
    @Benchmark
    @OperationsPerInvocation(2)
    public Object trade() {
        submit("alice", Side.SELL, MID, 1);
        return submit("bob", Side.BUY, MID, 1);
    }

    // Ten orders at ten prices, and another that trades with all of them
    @Benchmark
    @OperationsPerInvocation(11)
    public Object sweep() {
        for (int i = 0; i < 10; i++) submit("alice", Side.SELL, MID - 5 + i, 1);
        return submit("bob", Side.BUY, MID + 5, 10);
    }
}
