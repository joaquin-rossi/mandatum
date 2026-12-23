package mandatum;

import java.time.Instant;

// The trades of a symbol during an interval. lastTradeId tells which trades it includes: they have increasing ids.
public record Candle(Instant start, long open, long high, long low, long close, long qty, long trades, long lastTradeId) {
}
