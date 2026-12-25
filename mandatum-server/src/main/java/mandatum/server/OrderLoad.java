package mandatum.server;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

// How many orders are sent, and how long each one takes until it is recorded: now and in the last hour
@Component
public class OrderLoad {
    // Half of the orders took at most the median, and 99% of them at most p99. Null if there were none
    public record Interval(Instant start, double ordersPerSecond, Double medianMillis, Double p99Millis) {}

    public static final Duration INTERVAL = Duration.ofSeconds(30);
    private static final int INTERVALS = 120;
    // Of the times, each a quarter of a power of 2 of microseconds: what is told is at most 19% more than what it was
    private static final int STEPS = 128;

    private static class Counts {
        final long number;
        final long[] byStep = new long[STEPS];
        long total;

        Counts(long number) {
            this.number = number;
        }
    }

    private final OrderRate rate;
    private final Timer timer;
    // Oldest first. The last one is the current one
    private final Deque<Counts> intervals = new ArrayDeque<>();

    OrderLoad(OrderRate rate, MeterRegistry metrics) {
        this.rate = rate;
        timer = Timer.builder("mandatum.orders").description("Until they are recorded").publishPercentiles(.5, .99).register(metrics);
    }

    public <T> T measure(Supplier<T> submit) {
        rate.count();
        long start = System.nanoTime();
        try {
            return submit.get();
        } finally {
            long nanos = System.nanoTime() - start;
            timer.record(nanos, TimeUnit.NANOSECONDS);
            add(nanos / 1000);
        }
    }

    private synchronized void add(long micros) {
        var counts = current();
        counts.byStep[step(micros)]++;
        counts.total++;
    }

    private Counts current() {
        long number = Math.floorDiv(Instant.now().getEpochSecond(), INTERVAL.toSeconds());
        // The clock may go back
        if (!intervals.isEmpty() && intervals.getLast().number >= number) return intervals.getLast();
        for (long n = intervals.isEmpty() ? number : Math.max(intervals.getLast().number + 1, number - INTERVALS); n <= number; n++) {
            intervals.add(new Counts(n));
        }
        while (intervals.size() > INTERVALS + 1) intervals.removeFirst();
        return intervals.getLast();
    }

    public double perSecond() {
        return rate.perSecond();
    }

    // Those that ended, oldest first, since the server started
    public synchronized List<Interval> lastHour() {
        current();
        return intervals.stream().limit(intervals.size() - 1)
            .map(c -> new Interval(Instant.ofEpochSecond(c.number * INTERVAL.toSeconds()), (double) c.total / INTERVAL.toSeconds(), millis(c, .5), millis(c, .99)))
            .toList();
    }

    private static int step(long micros) {
        return micros <= 1 ? 0 : Math.min(STEPS - 1, (int) Math.ceil(Math.log(micros) / Math.log(2) * 4));
    }

    private static Double millis(Counts counts, double part) {
        if (counts.total == 0) return null;
        long wanted = (long) Math.ceil(counts.total * part), seen = 0;
        int step = 0;
        while ((seen += counts.byStep[step]) < wanted) step++;
        return Math.pow(2, step / 4.0) / 1000;
    }
}
