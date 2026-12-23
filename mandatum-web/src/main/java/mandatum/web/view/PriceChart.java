package mandatum.web.view;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import mandatum.web.client.Candle;
import mandatum.web.client.ChartRange;

// Candles and volume as SVG paths, in a box as wide as the number of candles and 100 high.
// change: from the first trade of the range to the last. up and down: the candles that closed at or above
// their open, and the others; idle: where nothing traded, the price before. gutter: characters of the longest price.
public record PriceChart(ChartRange range, boolean empty, String change, String changePercent, int direction,
                         Long high, Long low, long volume, String up, String down, String idle, String volumes, String topVolume,
                         List<Step> steps, List<PriceTick> prices, List<TimeTick> times, Long last, double lastTop, int gutter) {
    // The part of the chart that shows a candle when hovered: wider than it if there is room. In percentages;
    // center: of the candle, within the part
    public record Step(Candle candle, double left, double width, double center, boolean right) {}
    // labeled: not when the last price is written over it
    public record PriceTick(String price, double top, boolean labeled) {}
    public record TimeTick(Instant time, double left) {}

    private static final double BODY = 0.6, MARGIN = (1 - BODY) / 2;

    public static PriceChart of(List<Candle> candles, ChartRange range, Instant now) {
        int count = range.count();
        var from = range.from(now);
        var times = times(range, from);
        if (candles.isEmpty()) {
            return new PriceChart(range, true, null, null, 0, null, null, 0, "", "", "", "", "", List.of(), List.of(), times, null, 0, 0);
        }

        long high = candles.stream().mapToLong(Candle::high).max().orElseThrow();
        long low = candles.stream().mapToLong(Candle::low).min().orElseThrow();
        long volume = candles.stream().mapToLong(Candle::qty).sum();
        long open = candles.getFirst().open(), last = candles.getLast().close();
        var y = Scale.of(low, high);
        double topVolume = Rounding.up(candles.stream().mapToLong(Candle::qty).max().orElseThrow());

        var paths = new Paths();
        int next = -1;
        long close = 0;
        for (var c : candles) {
            int i = index(c, from, range);
            for (int idle = next; idle >= 0 && idle < i; idle++) paths.idle(idle, y.top(close));
            paths.candle(i, c, y, topVolume);
            next = i + 1;
            close = c.close();
        }
        for (int idle = next; idle < count; idle++) paths.idle(idle, y.top(close));

        return new PriceChart(range, false, signed(last - open), percent(open, last), Long.signum(last - open), high, low, volume,
            paths.up.toString(), paths.down.toString(), paths.idle.toString(), paths.volume.toString(), Format.number((long) topVolume),
            steps(candles, from, range), y.ticks(last), times, last, y.top(last),
            Math.max(Format.number((long) y.high).length(), Format.number((long) topVolume).length()));
    }

    private static int index(Candle candle, Instant from, ChartRange range) {
        return (int) Duration.between(from, candle.start()).dividedBy(range.getInterval());
    }

    private static String signed(long value) {
        return (value > 0 ? "+" : "") + Format.number(value);
    }

    static String percent(long from, long to) {
        var percent = BigDecimal.valueOf(to).subtract(BigDecimal.valueOf(from)).movePointRight(2)
            .divide(BigDecimal.valueOf(from), 2, RoundingMode.HALF_UP);
        return (percent.signum() > 0 ? "+" : "") + percent.toPlainString() + "%";
    }

    private static List<Step> steps(List<Candle> candles, Instant from, ChartRange range) {
        double count = range.count();
        var steps = new ArrayList<Step>();
        for (int n = 0; n < candles.size(); n++) {
            int i = index(candles.get(n), from, range);
            // Up to the middle of the space to the next one, if it is not far
            double left = n == 0 ? i - 1 : Math.max(i - 1, (index(candles.get(n - 1), from, range) + 1 + i) / 2.0);
            double right = n == candles.size() - 1 ? i + 2 : Math.min(i + 2, (i + 1 + index(candles.get(n + 1), from, range)) / 2.0);
            left = Math.max(0, left);
            right = Math.min(count, right);
            steps.add(new Step(candles.get(n), round(left * 100 / count), round((right - left) * 100 / count),
                round((i + 0.5 - left) * 100 / (right - left)), i >= count / 2));
        }
        return steps;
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

        List<PriceTick> ticks(long last) {
            var ticks = new ArrayList<PriceTick>();
            for (double price = low + step; price < high; price += step) {
                ticks.add(new PriceTick(Format.number((long) price), top(price), Math.abs(top(price) - top(last)) > 8));
            }
            return ticks;
        }
    }

    private static class Paths {
        private final StringBuilder up = new StringBuilder(), down = new StringBuilder(), idle = new StringBuilder(), volume = new StringBuilder();

        // The wick is only outside the body, which is hollow in those that went up
        void candle(int i, Candle c, Scale y, double topVolume) {
            double top = y.top(Math.max(c.open(), c.close())), bottom = y.top(Math.min(c.open(), c.close()));
            var path = c.close() >= c.open() ? up : down;
            append(path, "M%s,%sV%s", i + 0.5, y.top(c.high()), top);
            append(path, "M%s,%sV%s", i + 0.5, bottom, y.top(c.low()));
            append(path, "M%s,%sh%sV%sh-%sz", i + MARGIN, top, BODY, bottom, BODY);
            append(volume, "M%s,100h%sV%sh-%sz", i + MARGIN, BODY, round(100 - c.qty() * 100 / topVolume), BODY);
        }

        void idle(int i, double y) {
            append(idle, "M%s,%sh%s", i + MARGIN, y, BODY);
        }

        private static void append(StringBuilder path, String format, Object... values) {
            path.append(String.format(Locale.ROOT, format, values));
        }
    }
}
