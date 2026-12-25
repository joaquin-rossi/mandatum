package mandatum.web.view;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import mandatum.web.client.Candle;
import mandatum.web.client.ChartRange;
import mandatum.web.client.MandatumClient;
import mandatum.web.client.OwnTrade;
import mandatum.web.client.TradeInfo;

// The last price of each interval as a line, or its prices as candles, and the volume as bars. All are SVG paths in
// a box as wide as the number of intervals and 100 high. change: from the first trade of the range to the last.
// candles: null when it is a line. gutter: characters of the longest price.
public record PriceChart(ChartRange range, boolean empty, String change, String changePercent, int direction,
                         Long high, Long low, long volume, BigDecimal turnover, String line, String area, Candles candles, String volumes,
                         List<Point> points, List<PriceTick> prices, List<TimeTick> times, Long last, double lastTop, int gutter) {
    // up and down: those that closed at or above their open, and the others; idle: where nothing traded
    public record Candles(String up, String down, String idle) {}
    // An interval, from the first with trades; without trades, the price is the one before. In percentages;
    // right: whether it is on the right half
    public record Point(Instant start, long open, long high, long low, long price, long qty, long turnover, long trades, double left, double width, double top, boolean right, Own own) {}
    // What the user bought and sold in an interval, null if nothing. In percentages, as in the points
    public record Own(Side bought, Side sold) {}
    public record Side(long qty, BigDecimal averagePrice, double top) {}
    // labeled: not when the last price is written over it
    public record PriceTick(String price, double top, boolean labeled) {}
    public record TimeTick(Instant time, double left) {}

    private static final double BAR = 0.6, MARGIN = (1 - BAR) / 2;

    public static PriceChart of(List<Candle> candles, ChartRange range, boolean asCandles, int decimals, List<OwnTrade> ownTrades, Instant now) {
        var from = range.from(now);
        var times = times(range, from);
        if (candles.isEmpty()) {
            return new PriceChart(range, true, null, null, 0, null, null, 0, null, "", "", null, "", List.of(), List.of(), times, null, 0, 0);
        }

        long high = candles.stream().mapToLong(Candle::high).max().orElseThrow();
        long low = candles.stream().mapToLong(Candle::low).min().orElseThrow();
        long volume = candles.stream().mapToLong(Candle::qty).sum();
        long open = candles.getFirst().open(), last = candles.getLast().close();
        // The line only has the last price of each interval, where the user may have traded at others
        var drawn = LongStream.concat(candles.stream().mapToLong(Candle::close), ownTrades.stream().mapToLong(t -> t.fill().price())).summaryStatistics();
        var y = asCandles ? Scale.of(low, high) : Scale.of(drawn.getMin(), drawn.getMax());
        double topVolume = Rounding.up(candles.stream().mapToLong(Candle::qty).max().orElseThrow());

        var points = points(candles, range, from, y, own(ownTrades, range, y));
        int first = range.count() - points.size();
        var line = new StringBuilder("M" + first + "," + points.getFirst().top());
        var volumes = new StringBuilder();
        for (int n = 0; n < points.size(); n++) {
            var p = points.get(n);
            line.append("L").append(first + n + 0.5).append(",").append(p.top());
            if (p.qty() > 0) {
                volumes.append("M").append(first + n + MARGIN).append(",100h").append(BAR)
                    .append("V").append(round(100 - p.qty() * 100 / topVolume)).append("h-").append(BAR).append("z");
            }
        }
        line.append("H").append(range.count());

        return new PriceChart(range, false, (last > open ? "+" : "") + Format.price(last - open, decimals), percent(open, last), direction(open, last),
            high, low, volume, turnover(candles), line.toString(), line + "V100H" + first + "z",
            asCandles ? candles(points, first, y) : null, volumes.toString(),
            points, y.ticks(last, decimals), times, last, y.top(last), Format.price((long) y.high, decimals).length());
    }

    private static List<Point> points(List<Candle> candles, ChartRange range, Instant from, Scale y, Map<Instant, Own> own) {
        double count = range.count();
        var points = new ArrayList<Point>();
        int next = 0;
        Candle last = null;
        for (int i = 0; i < range.count(); i++) {
            var start = from.plus(range.getInterval().multipliedBy(i));
            boolean traded = next < candles.size() && candles.get(next).start().equals(start);
            if (traded) last = candles.get(next++);
            if (last == null) continue;
            long close = last.close();
            points.add(new Point(start, traded ? last.open() : close, traded ? last.high() : close, traded ? last.low() : close, close,
                traded ? last.qty() : 0, traded ? last.turnover() : 0, traded ? last.trades() : 0,
                round(i * 100 / count), round(100 / count), y.top(close), i >= count / 2, own.get(start)));
        }
        return points;
    }

    // Newest first. If there may be more, the last interval may not have all of its trades
    private static Map<Instant, Own> own(List<OwnTrade> trades, ChartRange range, Scale y) {
        var byStart = trades.stream().collect(Collectors.groupingBy(t -> range.start(t.time())));
        if (trades.size() == MandatumClient.MAX_OWN_TRADES) byStart.remove(range.start(trades.getLast().time()));
        return byStart.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> new Own(side(e.getValue(), "BUY", y), side(e.getValue(), "SELL", y))));
    }

    private static Side side(List<OwnTrade> trades, String side, Scale y) {
        var own = trades.stream().filter(t -> t.side().equals(side)).map(OwnTrade::fill).toList();
        if (own.isEmpty()) return null;
        long qty = own.stream().mapToLong(TradeInfo.Fill::qty).sum();
        var value = own.stream().map(f -> BigDecimal.valueOf(f.price()).multiply(BigDecimal.valueOf(f.qty()))).reduce(BigDecimal.ZERO, BigDecimal::add);
        var average = value.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP);
        // They may be newer than the candles
        return new Side(qty, average, Math.clamp(y.top(average.doubleValue()), 0, 100));
    }

    // A body from the open to the close, and a line to the highest price and another to the lowest
    private static Candles candles(List<Point> points, int first, Scale y) {
        StringBuilder up = new StringBuilder(), down = new StringBuilder(), idle = new StringBuilder();
        for (int n = 0; n < points.size(); n++) {
            var p = points.get(n);
            double left = first + n + MARGIN, center = first + n + 0.5;
            if (p.qty() == 0) {
                idle.append("M").append(left).append(",").append(p.top()).append("h").append(BAR);
                continue;
            }
            double top = y.top(Math.max(p.open(), p.price())), bottom = y.top(Math.min(p.open(), p.price()));
            (p.price() >= p.open() ? up : down)
                .append("M").append(center).append(",").append(y.top(p.high())).append("V").append(top)
                .append("M").append(center).append(",").append(bottom).append("V").append(y.top(p.low()))
                .append("M").append(left).append(",").append(top).append("h").append(BAR).append("V").append(bottom).append("h-").append(BAR).append("z");
        }
        return new Candles(up.toString(), down.toString(), idle.toString());
    }

    static BigDecimal turnover(List<Candle> candles) {
        return candles.stream().map(c -> BigDecimal.valueOf(c.turnover())).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    static String percent(long from, long to) {
        return (direction(from, to) > 0 ? "+" : "") + change(from, to).toPlainString() + "%";
    }

    // That of the percentage as it is shown: none for 0.00%
    static int direction(long from, long to) {
        return change(from, to).signum();
    }

    private static BigDecimal change(long from, long to) {
        return BigDecimal.valueOf(to).subtract(BigDecimal.valueOf(from)).movePointRight(2)
            .divide(BigDecimal.valueOf(from), 2, RoundingMode.HALF_UP);
    }

    private static List<TimeTick> times(ChartRange range, Instant from) {
        var ticks = new ArrayList<TimeTick>();
        for (var t = range.firstTick(from); ; t = t.plus(range.getTick())) {
            double left = ((double) Duration.between(from, t).toSeconds() / range.getInterval().toSeconds() + 0.5) * 100 / range.count();
            // Those at the ends would be cut
            if (left > 96) return ticks;
            if (left >= 4) ticks.add(new TimeTick(t, round(left)));
        }
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }

    // From one round price to another, so it changes only when the prices leave it
    private record Scale(double low, double high, double step) {
        static Scale of(long low, long high) {
            double step = Rounding.step(Math.max(1, (high - low) / 5.0));
            double bottom = Math.floor(low / step) * step, top = Math.ceil(high / step) * step;
            // Not on the border
            if (bottom == low) bottom = Math.max(0, bottom - step);
            if (top == high) top += step;
            return new Scale(bottom, top, step);
        }

        double top(double price) {
            return round((high - price) * 100 / (high - low));
        }

        List<PriceTick> ticks(long last, int decimals) {
            var ticks = new ArrayList<PriceTick>();
            for (double price = low + step; price < high; price += step) {
                ticks.add(new PriceTick(Format.price((long) price, decimals), top(price), Math.abs(top(price) - top(last)) > 12));
            }
            return ticks;
        }
    }
}
