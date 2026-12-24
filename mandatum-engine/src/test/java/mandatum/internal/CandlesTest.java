package mandatum.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import mandatum.Candle;
import mandatum.PriceQty;

class CandlesTest {
    private static final Duration FIVE_MINUTES = Duration.ofMinutes(5);

    private static Instant at(String time) {
        return Instant.parse("2026-01-02T" + time + "Z");
    }

    @Test
    void joinsThoseOfTheSameInterval() {
        var joined = Candles.join(List.of(
            new Candle(at("10:01:00"), 10, 12, 9, 11, 5, 50, 2, 1),
            new Candle(at("10:04:00"), 11, 15, 11, 14, 3, 40, 1, 2),
            // 10:05 has no trades: the next interval starts with the first that has
            new Candle(at("10:07:00"), 14, 14, 8, 8, 1, 8, 1, 3)), FIVE_MINUTES);

        assertEquals(List.of(
            new Candle(at("10:00:00"), 10, 15, 9, 14, 8, 90, 3, 2),
            new Candle(at("10:05:00"), 14, 14, 8, 8, 1, 8, 1, 3)), joined);
    }

    @Test
    void aTurnoverThatDoesNotFitStaysAtTheMaximum() {
        assertEquals(20, Candles.turnover(new PriceQty(10, 2)));
        assertEquals(Long.MAX_VALUE, Candles.turnover(new PriceQty(Long.MAX_VALUE, 2)));

        var most = new Candle(at("10:00:00"), 1, 1, 1, 1, 1, Long.MAX_VALUE - 1, 1, 0);
        var more = new Candle(at("10:01:00"), 2, 2, 2, 2, 1, 2, 1, 1);
        assertEquals(Long.MAX_VALUE, Candles.join(List.of(most, more), FIVE_MINUTES).getFirst().turnover());
    }

    @Test
    void anIntervalWithoutTradesHasNone() {
        var first = new Candle(at("10:00:00"), 1, 1, 1, 1, 1, 1, 1, 0);
        var second = new Candle(at("11:00:00"), 2, 2, 2, 2, 1, 2, 1, 1);

        assertEquals(List.of(first, second), Candles.join(List.of(first, second), FIVE_MINUTES));
        assertEquals(List.of(), Candles.join(List.of(), FIVE_MINUTES));
    }

    @Test
    void startsAtAMultipleOfTheInterval() {
        assertEquals(at("10:05:00"), Candles.start(at("10:09:59.999"), FIVE_MINUTES));
        assertEquals(at("10:10:00"), Candles.start(at("10:10:00"), FIVE_MINUTES));
        assertEquals(at("08:00:00"), Candles.start(at("10:10:00"), Duration.ofHours(8)));
    }
}
