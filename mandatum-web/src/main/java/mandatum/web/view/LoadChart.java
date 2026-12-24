package mandatum.web.view;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import mandatum.web.client.MandatumClient.LoadInterval;

// Something about the orders in the last hour, from 0 up. The lines are SVG paths in a box as wide as the number of
// intervals and 100 high, with gaps where there is nothing to tell
public record LoadChart(boolean empty, int width, List<Line> lines, List<Tick> ticks, List<TimeTick> times, List<Point> points, int gutter) {
    // css: its color
    public record Line(String name, String css, String path) {}
    public record Tick(String value, double top) {}
    public record TimeTick(Instant time, double left) {}
    // An interval, with a value for each line. In percentages; right: whether it is on the right half
    public record Point(Instant start, List<String> values, double left, double width, boolean right) {}

    private record Series(String name, String css, Function<LoadInterval, Double> value) {}

    private static final Duration INTERVAL = Duration.ofSeconds(30), TICK = Duration.ofMinutes(10);
    private static final int COUNT = 120;

    public static LoadChart rate(List<LoadInterval> intervals, Instant now) {
        return of(intervals, now, List.of(new Series("Orders", "series-1", LoadInterval::ordersPerSecond)));
    }

    public static LoadChart latency(List<LoadInterval> intervals, Instant now) {
        return of(intervals, now, List.of(new Series("Median", "series-1", LoadInterval::medianMillis), new Series("99%", "series-2", LoadInterval::p99Millis)));
    }

    private static LoadChart of(List<LoadInterval> intervals, Instant now, List<Series> series) {
        // The current one has not ended
        var from = Instant.ofEpochSecond(Math.floorDiv(now.getEpochSecond(), INTERVAL.toSeconds()) * INTERVAL.toSeconds()).minus(INTERVAL.multipliedBy(COUNT));
        var byStart = intervals.stream().collect(Collectors.toMap(LoadInterval::start, i -> i));
        double max = intervals.stream().flatMap(i -> series.stream().map(s -> s.value.apply(i))).filter(Objects::nonNull).mapToDouble(v -> v).max().orElse(0);
        double top = Rounding.up(Math.max(1, max));
        var lines = series.stream().map(s -> new Line(s.name, s.css, path(byStart, from, s.value, top))).toList();
        var ticks = Stream.of(top, top / 2).map(v -> new Tick(value(v), 100 - v * 100 / top)).toList();
        return new LoadChart(max == 0, COUNT, lines, ticks, times(from), points(byStart, from, series), ticks.stream().mapToInt(t -> t.value.length()).max().orElseThrow());
    }

    private static String path(Map<Instant, LoadInterval> byStart, Instant from, Function<LoadInterval, Double> value, double top) {
        var path = new StringBuilder();
        boolean drawing = false;
        for (int i = 0; i < COUNT; i++) {
            var interval = byStart.get(from.plus(INTERVAL.multipliedBy(i)));
            var v = interval == null ? null : value.apply(interval);
            if (v != null) {
                // One with nothing beside it is a dot
                path.append(drawing ? "L" : "M").append(i + 0.5).append(",").append(round(100 - v * 100 / top));
                if (!drawing) path.append("h0");
            }
            drawing = v != null;
        }
        return path.toString();
    }

    private static List<Point> points(Map<Instant, LoadInterval> byStart, Instant from, List<Series> series) {
        var points = new ArrayList<Point>();
        for (int i = 0; i < COUNT; i++) {
            var start = from.plus(INTERVAL.multipliedBy(i));
            var interval = byStart.get(start);
            if (interval == null) continue;
            var values = series.stream().map(s -> s.value.apply(interval)).map(v -> v == null ? "–" : value(v)).toList();
            points.add(new Point(start, values, round(i * 100.0 / COUNT), round(100.0 / COUNT), i >= COUNT / 2));
        }
        return points;
    }

    private static List<TimeTick> times(Instant from) {
        var ticks = new ArrayList<TimeTick>();
        long every = TICK.toSeconds();
        for (long t = Math.ceilDiv(from.getEpochSecond(), every) * every; ; t += every) {
            double left = (t - from.getEpochSecond()) * 100.0 / INTERVAL.multipliedBy(COUNT).toSeconds();
            // Those at the ends would be cut
            if (left > 96) return ticks;
            if (left >= 4) ticks.add(new TimeTick(Instant.ofEpochSecond(t), round(left)));
        }
    }

    // With decimals only when it is small
    private static String value(double value) {
        return new DecimalFormat(value >= 100 ? "#,##0" : value >= 10 ? "0.#" : "0.##", DecimalFormatSymbols.getInstance(Locale.US)).format(value);
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }
}
