package mandatum.internal;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import mandatum.Candle;
import mandatum.PriceQty;

final class Candles {
    private Candles() {}

    static Instant start(Instant time, Duration interval) {
        return Instant.ofEpochSecond(time.getEpochSecond() - Math.floorMod(time.getEpochSecond(), interval.toSeconds()));
    }

    static Candle of(Instant time, BookEvent.Matched m) {
        long price = m.fill().price();
        return new Candle(time, price, price, price, price, m.fill().qty(), turnover(m.fill()), 1, m.tradeId());
    }

    // More than a long can hold stays at the maximum, as in the database
    static long turnover(PriceQty fill) {
        return BigInteger.valueOf(fill.price()).multiply(BigInteger.valueOf(fill.qty())).min(BigInteger.valueOf(Long.MAX_VALUE)).longValue();
    }

    private static long saturatedAdd(long a, long b) {
        return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b;
    }

    // candles: oldest first, each within one interval
    static List<Candle> join(List<Candle> candles, Duration interval) {
        var joined = new ArrayList<Candle>();
        for (var c : candles) {
            var start = start(c.start(), interval);
            var last = joined.isEmpty() ? null : joined.getLast();
            if (last == null || !last.start().equals(start)) {
                joined.add(new Candle(start, c.open(), c.high(), c.low(), c.close(), c.qty(), c.turnover(), c.trades(), c.lastTradeId()));
            } else {
                joined.set(joined.size() - 1, new Candle(start, last.open(), Math.max(last.high(), c.high()), Math.min(last.low(), c.low()),
                    c.close(), last.qty() + c.qty(), saturatedAdd(last.turnover(), c.turnover()), last.trades() + c.trades(), c.lastTradeId()));
            }
        }
        return joined;
    }
}
