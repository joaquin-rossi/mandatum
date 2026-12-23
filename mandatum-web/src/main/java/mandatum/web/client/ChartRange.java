package mandatum.web.client;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// How far back a price chart goes, with the interval of its candles and of the times on its axis
@Getter
@RequiredArgsConstructor
public enum ChartRange {
    MINUTE("1m", "minute", Duration.ofMinutes(1), Duration.ofSeconds(1), Duration.ofSeconds(10)),
    FIVE_MINUTES("5m", "5 minutes", Duration.ofMinutes(5), Duration.ofSeconds(5), Duration.ofMinutes(1)),
    HOUR("1H", "hour", Duration.ofHours(1), Duration.ofMinutes(1), Duration.ofMinutes(10)),
    SIX_HOURS("6H", "6 hours", Duration.ofHours(6), Duration.ofMinutes(5), Duration.ofHours(1)),
    DAY("1D", "24 hours", Duration.ofDays(1), Duration.ofMinutes(15), Duration.ofHours(4)),
    WEEK("1W", "7 days", Duration.ofDays(7), Duration.ofHours(2), Duration.ofDays(1)),
    MONTH("1M", "30 days", Duration.ofDays(30), Duration.ofHours(8), Duration.ofDays(5));

    private final String label;
    private final String text;
    private final Duration span;
    private final Duration interval;
    private final Duration tick;

    // The usual one if there is no such label
    public static ChartRange of(String label) {
        return Arrays.stream(values()).filter(r -> r.label.equals(label)).findFirst().orElse(DAY);
    }

    public int count() {
        return (int) span.dividedBy(interval);
    }

    public Instant start(Instant time) {
        return floor(time, interval);
    }

    // Of the first candle; the last one is the current one
    public Instant from(Instant now) {
        return start(now).minus(interval.multipliedBy(count() - 1));
    }

    static Instant floor(Instant time, Duration interval) {
        return Instant.ofEpochSecond(time.getEpochSecond() - Math.floorMod(time.getEpochSecond(), interval.toSeconds()));
    }

    public Instant firstTick(Instant from) {
        var tick = floor(from, this.tick);
        return tick.isBefore(from) ? tick.plus(this.tick) : tick;
    }
}
