package mandatum;

import java.time.Instant;

// The trades of a symbol during an interval. turnover: the sum of price by qty of each. lastTradeId tells which trades it includes: they have increasing ids.
public record Candle(Instant start, long open, long high, long low, long close, long qty, long turnover, long trades, long lastTradeId) {
}
