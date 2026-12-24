package mandatum.server;

import org.springframework.stereotype.Component;

// The orders sent in the last seconds
@Component
public class OrderRate {
    private static final int SECONDS = 10;

    // Of the current second and those before, by the remainder of dividing them by the length
    private final long[] counts = new long[SECONDS + 1];
    private long second = now();

    public synchronized void count() {
        advance();
        counts[(int) (second % counts.length)]++;
    }

    public synchronized double perSecond() {
        advance();
        long total = 0;
        for (int i = 1; i <= SECONDS; i++) total += counts[(int) ((second - i) % counts.length)];
        return (double) total / SECONDS;
    }

    private void advance() {
        for (long now = now(), missing = Math.min(now - second, counts.length); missing > 0; missing--) {
            counts[(int) ((now - missing + 1) % counts.length)] = 0;
            second = now;
        }
    }

    // Since another moment, but it never goes back
    private static long now() {
        return Math.floorDiv(System.nanoTime(), 1_000_000_000L) + (1L << 40);
    }
}
