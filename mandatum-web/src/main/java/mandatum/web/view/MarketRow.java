package mandatum.web.view;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import mandatum.web.client.Candle;
import mandatum.web.client.ChartRange;
import mandatum.web.client.MarketData;

// A symbol in the list. The rest is about the last 24 hours, and null or empty if nothing traded;
// line: the price as an SVG path, in a box as wide as the number of candles and 100 high
public record MarketRow(MarketData.Summary summary, String change, int direction, Long volume, BigDecimal turnover, String line) {
    public static MarketRow of(MarketData.Summary summary, List<Candle> day, Instant now) {
        if (day.isEmpty()) return new MarketRow(summary, null, 0, null, null, "");
        long open = day.getFirst().open(), last = day.getLast().close();
        return new MarketRow(summary, PriceChart.percent(open, last), Long.signum(last - open),
            day.stream().mapToLong(Candle::qty).sum(), PriceChart.turnover(day), line(day, ChartRange.DAY.from(now)));
    }

    // In steps, as the price stays until the next trade
    private static String line(List<Candle> day, Instant from) {
        long high = day.stream().mapToLong(Candle::close).max().orElseThrow();
        long low = day.stream().mapToLong(Candle::close).min().orElseThrow();
        var path = new StringBuilder();
        for (var c : day) {
            long x = Duration.between(from, c.start()).dividedBy(ChartRange.DAY.getInterval());
            long y = high == low ? 50 : Math.round(95 - (c.close() - low) * 90.0 / (high - low));
            path.append(path.isEmpty() ? "M" + x + "," + y : "H" + x + "V" + y);
        }
        return path.append("H").append(ChartRange.DAY.count()).toString();
    }
}
