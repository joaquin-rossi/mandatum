package mandatum.web.view;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import mandatum.web.client.MarketData;

// group: how far apart the levels shown are; groups: the ones to choose from. more: whether there are levels not shown
public record BookView(List<Row> bids, List<Row> asks, String spread, String spreadPercent, String mid, DepthChart chart,
                       long group, List<Long> groups, boolean more) {
    private static final int MAX_ROWS = 15;

    public record Row(long price, long qty, long total) {}

    public static BookView of(MarketData.Depth depth, long group) {
        var bids = rows(depth.bids());
        var asks = rows(depth.asks());

        String spread = null, spreadPercent = null, mid = null;
        if (!bids.isEmpty() && !asks.isEmpty()) {
            long bid = bids.getFirst().price(), ask = asks.getFirst().price();
            var midPrice = BigDecimal.valueOf(bid).add(BigDecimal.valueOf(ask)).divide(BigDecimal.TWO);
            spread = Format.number(ask - bid);
            mid = Format.decimal(midPrice);
            spreadPercent = BigDecimal.valueOf(ask - bid).movePointRight(2)
                .divide(midPrice, 2, RoundingMode.HALF_UP).toPlainString() + "%";
        }
        var groups = groups(bids, asks);
        if (!groups.contains(group)) group = 1;
        var shownBids = rows(grouped(depth.bids(), group, false));
        var shownAsks = rows(grouped(depth.asks(), group, true));
        return new BookView(shownBids.stream().limit(MAX_ROWS).toList(), shownAsks.stream().limit(MAX_ROWS).toList(),
            spread, spreadPercent, mid, DepthChart.of(bids, asks), group, groups, shownBids.size() > MAX_ROWS || shownAsks.size() > MAX_ROWS);
    }

    // One by one, and about 0.1%, 1% and 10% of the price
    private static List<Long> groups(List<Row> bids, List<Row> asks) {
        if (bids.isEmpty() && asks.isEmpty()) return List.of(1L);
        long price = (bids.isEmpty() ? asks : bids).getFirst().price();
        long magnitude = 1;
        while (price / magnitude >= 10) magnitude *= 10;
        return LongStream.of(1, magnitude / 1000, magnitude / 100, magnitude / 10).filter(g -> g > 0).distinct().boxed().toList();
    }

    // Away from the mid, so a price shown is never better than the orders in it
    private static List<MarketData.Level> grouped(List<MarketData.Level> levels, long group, boolean up) {
        var qtys = new LinkedHashMap<Long, Long>();
        for (var l : levels) {
            long price = l.price() - l.price() % group;
            if (up && price < l.price()) price = saturatedAdd(price, group);
            qtys.merge(price, l.qty(), BookView::saturatedAdd);
        }
        return qtys.entrySet().stream().map(e -> new MarketData.Level(e.getKey(), e.getValue())).toList();
    }

    // As a percentage of the largest level shown
    public int bar(Row row) {
        long max = Stream.concat(bids.stream(), asks.stream()).mapToLong(Row::qty).max().orElse(1);
        return (int) Math.round(row.qty() * 100.0 / max);
    }

    // Extreme prices or quantities stay at the maximum instead of turning negative
    private static long saturatedAdd(long a, long b) {
        return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b;
    }

    private static List<Row> rows(List<MarketData.Level> levels) {
        var rows = new ArrayList<Row>(levels.size());
        long total = 0;
        for (var l : levels) {
            total = saturatedAdd(total, l.qty());
            rows.add(new Row(l.price(), l.qty(), total));
        }
        return rows;
    }

    // Cumulative depth as SVG paths in a 1000 x 200 box; prices grow to the right
    public record DepthChart(boolean empty, String bidArea, String bidLine, String askArea, String askLine,
                             double spreadX, double spreadWidth, List<Step> steps, List<Tick> ticks, List<QtyTick> qtyTicks, boolean trimmed) {
        // A level's part of the chart, from its price to the next level's. All in percentages of the chart;
        // right: whether the price is on its right half
        public record Step(String side, long price, long qty, long total, double left, double width, double height, boolean right) {}
        public record Tick(String price, double left) {}
        public record QtyTick(String qty, double bottom) {}

        static final double WIDTH = 1000, HEIGHT = 200;
        // As a fraction of the mid price, and at least this many ticks for low prices
        static final double MAX_RANGE = 0.1, MIN_TICKS = 5;

        static DepthChart of(List<Row> bids, List<Row> asks) {
            if (bids.isEmpty() && asks.isEmpty()) {
                return new DepthChart(true, "", "", "", "", 0, 0, List.of(), List.of(), List.of(), false);
            }
            // Centered on the mid price and wide enough for every level, but no further than MAX_RANGE:
            // otherwise a single order far away would flatten the rest
            double bestBid = (bids.isEmpty() ? asks : bids).getFirst().price();
            double bestAsk = (asks.isEmpty() ? bids : asks).getFirst().price();
            double mid = (bestBid + bestAsk) / 2;
            double furthest = Math.max(
                bids.isEmpty() ? 0 : mid - bids.getLast().price(),
                asks.isEmpty() ? 0 : asks.getLast().price() - mid);
            double limit = Math.max(MIN_TICKS, Math.max(mid * MAX_RANGE, (bestAsk - bestBid) * 2));
            boolean trimmed = furthest > limit;
            // In round steps, so the scale does not change each time the book does
            double range = roundUp((trimmed ? limit : furthest) * 1.15 + 1);
            double step = Math.max(1, range / 10);
            double center = Math.round(mid / step) * step;
            long low = (long) Math.max(0, Math.floor(center - range));
            long high = (long) Math.ceil(center + range);
            bids = bids.stream().filter(r -> r.price() >= low).toList();
            asks = asks.stream().filter(r -> r.price() <= high).toList();
            long maxDepth = Math.max(bids.isEmpty() ? 0 : bids.getLast().total(), asks.isEmpty() ? 0 : asks.getLast().total());

            var scale = new Scale(low, high, maxDepth);
            var bid = steps(bids, scale, low);
            var ask = steps(asks, scale, high);

            double spreadX = 0, spreadWidth = 0;
            if (!bids.isEmpty() && !asks.isEmpty()) {
                spreadX = scale.x(bids.getFirst().price());
                spreadWidth = scale.x(asks.getFirst().price()) - spreadX;
            }
            var hover = new ArrayList<Step>();
            addSteps(hover, "bid", bids, scale, low);
            addSteps(hover, "ask", asks, scale, high);
            return new DepthChart(false, bid.area, bid.line, ask.area, ask.line, spreadX, spreadWidth,
                hover, ticks(scale), qtyTicks(scale), trimmed);
        }

        private static void addSteps(List<Step> steps, String side, List<Row> rows, Scale scale, long end) {
            for (int i = 0; i < rows.size(); i++) {
                var r = rows.get(i);
                double x = scale.x(r.price()), next = scale.x(i + 1 < rows.size() ? rows.get(i + 1).price() : end);
                steps.add(new Step(side, r.price(), r.qty(), r.total(), percent(Math.min(x, next), WIDTH), percent(Math.abs(next - x), WIDTH),
                    percent(HEIGHT - scale.y(r.total()), HEIGHT), x > WIDTH / 2));
            }
        }

        private static double percent(double value, double of) {
            return Math.round(value * 10_000 / of) / 100.0;
        }

        // Round prices, as many as fit with their length
        private static List<Tick> ticks(Scale scale) {
            int length = Format.number(scale.high).length();
            int max = length <= 7 ? 10 : length <= 11 ? 6 : 2;
            var ticks = new ArrayList<Tick>();
            double step = roundStep((double) (scale.high - scale.low) / max);
            for (double price = Math.ceil(scale.low / step) * step; price <= scale.high; price += step) {
                var left = percent(scale.x((long) price), WIDTH);
                // Those at the ends would be cut
                if (left >= 4 && left <= 96) ticks.add(new Tick(Format.number((long) price), left));
            }
            return ticks;
        }

        // Round quantities; one at the top would be cut
        private static List<QtyTick> qtyTicks(Scale scale) {
            var ticks = new ArrayList<QtyTick>();
            double step = roundStep(scale.top() / 4);
            for (double qty = step; qty <= scale.top() * 0.9; qty += step) {
                ticks.add(new QtyTick(Format.number((long) qty), percent(qty, scale.top())));
            }
            return ticks;
        }

        // The first of 1, 2, 5, 10, 20, 50... that is not less
        private static double roundStep(double atLeast) {
            for (double power = 1; ; power *= 10) {
                for (int factor : new int[] {1, 2, 5}) {
                    if (factor * power >= atLeast) return factor * power;
                }
            }
        }

        private static double roundUp(double atLeast) {
            for (double power = 1; ; power *= 10) {
                for (double factor : new double[] {1, 1.5, 2, 3, 4, 5, 6, 8}) {
                    double value = factor * power;
                    if (value >= atLeast && value == Math.rint(value)) return value;
                }
            }
        }

        private record Scale(long low, long high, long maxDepth) {
            double x(long price) {
                return round((price - low) * WIDTH / (high - low));
            }

            // Some room above the deepest side
            double top() {
                return roundUp(maxDepth * 1.1);
            }

            double y(long depth) {
                return round(HEIGHT - depth * HEIGHT / top());
            }

            private static double round(double v) {
                return Math.round(v * 10) / 10.0;
            }
        }

        private record Paths(String area, String line) {}

        // From the best price outwards: at each level the depth steps up by its quantity
        private static Paths steps(List<Row> rows, Scale scale, long end) {
            if (rows.isEmpty()) return new Paths("", "");
            var line = new StringBuilder();
            var x0 = scale.x(rows.getFirst().price());
            line.append("M").append(x0).append(",").append(HEIGHT);
            for (var r : rows) {
                var x = scale.x(r.price());
                line.append(" L").append(x).append(",").append(scale.y(r.total() - r.qty()));
                line.append(" L").append(x).append(",").append(scale.y(r.total()));
            }
            var xEnd = scale.x(end);
            line.append(" L").append(xEnd).append(",").append(scale.y(rows.getLast().total()));
            var area = line + " L" + xEnd + "," + HEIGHT + " Z";
            return new Paths(area, line.toString());
        }
    }
}
