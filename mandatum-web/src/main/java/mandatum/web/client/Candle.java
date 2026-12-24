package mandatum.web.client;

import java.time.Instant;

// The trades made during an interval, up to the one with lastTradeId. turnover: the sum of price by qty of each
public record Candle(Instant start, long open, long high, long low, long close, long qty, long turnover, long trades, long lastTradeId) {
    Candle plus(MarketData.Trade t) {
        return new Candle(start, open, Math.max(high, t.price()), Math.min(low, t.price()), t.price(), qty + t.qty(), turnover + t.price() * t.qty(), trades + 1, t.id());
    }

    static Candle of(Instant start, MarketData.Trade t) {
        return new Candle(start, t.price(), t.price(), t.price(), t.price(), t.qty(), t.price() * t.qty(), 1, t.id());
    }
}
