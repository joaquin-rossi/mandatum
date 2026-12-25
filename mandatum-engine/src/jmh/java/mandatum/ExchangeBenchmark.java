package mandatum;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

// With everything on disk: each operation returns once it is recorded. Every caller sends its orders one after the other,
// all of them in the same symbol
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 10, time = 2)
@Fork(1)
public class ExchangeBenchmark {
    @State(Scope.Benchmark)
    public static class Market {
        Exchange exchange;
        private Path dir;

        @Setup
        public void open() throws IOException {
            dir = Files.createTempDirectory("mandatum-jmh");
            exchange = Exchange.open(dir.resolve("exchange.db"));
            exchange.admin().createSymbol("SPY");
        }

        @TearDown
        public void close() throws IOException {
            exchange.close();
            try (var files = Files.walk(dir)) {
                files.sorted(Comparator.reverseOrder()).forEach(Market::delete);
            }
        }

        private static void delete(Path file) {
            try {
                Files.delete(file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    @State(Scope.Thread)
    public static class Traders {
        TraderConnection buyer;
        TraderConnection seller;

        @Setup(Level.Trial)
        public void connect(Market market) {
            long thread = Thread.currentThread().threadId();
            buyer = market.exchange.connectTrader("buyer-" + thread);
            seller = market.exchange.connectTrader("seller-" + thread);
        }
    }

    // An order that stays on the book, and another that trades with it
    private static SubmitResult trade(Traders traders) {
        traders.seller.submit("SPY", new Order(Side.SELL, new PriceQty(100, 1)));
        return traders.buyer.submit("SPY", new Order(Side.BUY, new PriceQty(100, 1)));
    }

    @Benchmark
    @OperationsPerInvocation(2)
    @Threads(1)
    public SubmitResult callers1(Market market, Traders traders) {
        return trade(traders);
    }

    @Benchmark
    @OperationsPerInvocation(2)
    @Threads(16)
    public SubmitResult callers16(Market market, Traders traders) {
        return trade(traders);
    }

    @Benchmark
    @OperationsPerInvocation(2)
    @Threads(64)
    public SubmitResult callers64(Market market, Traders traders) {
        return trade(traders);
    }

    @Benchmark
    @OperationsPerInvocation(2)
    @Threads(256)
    public SubmitResult callers256(Market market, Traders traders) {
        return trade(traders);
    }
}
