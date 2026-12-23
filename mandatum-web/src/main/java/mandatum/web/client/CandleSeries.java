package mandatum.web.client;

import java.time.Instant;
import java.util.List;
import java.util.TreeMap;

// The candles of a symbol for a range, kept up to date with each trade
class CandleSeries {
    private final ChartRange range;
    private final TreeMap<Instant, Candle> candles = new TreeMap<>();
    private long lastTradeId = -1;

    CandleSeries(ChartRange range) {
        this.range = range;
    }

    void load(List<Candle> loaded) {
        candles.clear();
        for (var c : loaded) candles.put(c.start(), c);
        lastTradeId = loaded.isEmpty() ? -1 : loaded.getLast().lastTradeId();
    }

    void add(MarketData.Trade trade) {
        if (trade.id() <= lastTradeId) return;
        var from = range.from(Instant.now());
        candles.headMap(from).clear();
        if (trade.time().isBefore(from)) return;
        lastTradeId = trade.id();
        candles.merge(range.start(trade.time()), Candle.of(range.start(trade.time()), trade), (c, added) -> c.plus(trade));
    }

    List<Candle> since(Instant from) {
        return List.copyOf(candles.tailMap(from).values());
    }
}
