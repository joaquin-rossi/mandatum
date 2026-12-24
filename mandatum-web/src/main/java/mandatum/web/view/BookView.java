package mandatum.web.view;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import mandatum.web.client.MarketData;
import mandatum.web.client.OpenOrder;
import mandatum.web.client.OpenOrder;

// group: how far apart the levels shown are; groups: the ones to choose from;
// ownBids, ownAsks: how much of each level is of the trader, by its price
public record BookView(List<Row> bids, List<Row> asks, String spread, String spreadPercent, String mid, DepthChart chart,
                       long group, List<Long> groups, Map<Long, Long> ownBids, Map<Long, Long> ownAsks) {
    private static final int MAX_ROWS = 15;

    public record Row(long price, long qty, long total) {}

    public static BookView of(MarketData.Depth depth, List<OpenOrder> own, long group, int decimals) {
        var bids = rows(depth.bids());
        var asks = rows(depth.asks());

        String spread = null, spreadPercent = null, mid = null;
        if (!bids.isEmpty() && !asks.isEmpty()) {
            long bid = bids.getFirst().price(), ask = asks.getFirst().price();
            var midPrice = BigDecimal.valueOf(bid).add(BigDecimal.valueOf(ask)).divide(BigDecimal.TWO);
            spread = Format.price(ask - bid, decimals);
            mid = Format.average(midPrice, decimals);
            spreadPercent = BigDecimal.valueOf(ask - bid).movePointRight(2)
                .divide(midPrice, 2, RoundingMode.HALF_UP).toPlainString() + "%";
        }
        if (!isPowerOfTen(group)) group = usualGroup(bids, asks);
        var groups = groups(bids, asks, group);
        var shownBids = rows(grouped(depth.bids(), group, false)).stream().limit(MAX_ROWS).toList();
        var shownAsks = rows(grouped(depth.asks(), group, true)).stream().limit(MAX_ROWS).toList();
        return new BookView(shownBids, shownAsks, spread, spreadPercent, mid, DepthChart.of(depth, decimals), group, groups,
            own(own, "BUY", group), own(own, "SELL", group));
    }

    private static Map<Long, Long> own(List<OpenOrder> orders, String side, long group) {
        var levels = orders.stream().filter(o -> !o.waiting() && o.side().equals(side)).map(o -> new MarketData.Level(o.price(), o.remaining())).toList();
        return grouped(levels, group, side.equals("SELL")).stream().collect(Collectors.toMap(MarketData.Level::price, MarketData.Level::qty));
    }

    // One by one, and about 0.1%, 1% and 10% of the price. Also the chosen one, which stays when the price
    // moves to where it would not be offered.
    private static List<Long> groups(List<Row> bids, List<Row> asks, long chosen) {
        long price = bestPrice(bids, asks);
        long magnitude = 1;
        while (price / magnitude >= 10) magnitude *= 10;
        return LongStream.of(1, magnitude / 1000, magnitude / 100, magnitude / 10, chosen).filter(g -> g > 0).distinct().sorted().boxed().toList();
    }

    // The first with which the rows of a side cover 0.5% of the price
    private static long usualGroup(List<Row> bids, List<Row> asks) {
        long group = 1;
        while (group * MAX_ROWS < bestPrice(bids, asks) / 200) group *= 10;
        return group;
    }

    private static long bestPrice(List<Row> bids, List<Row> asks) {
        return bids.isEmpty() && asks.isEmpty() ? 1 : (bids.isEmpty() ? asks : bids).getFirst().price();
    }

    private static boolean isPowerOfTen(long value) {
        while (value >= 10 && value % 10 == 0) value /= 10;
        return value == 1;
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
                             double spreadX, double spreadWidth, List<Step> steps, List<Tick> ticks, List<QtyTick> qtyTicks) {
        // A level's part of the chart, from its price to the next level's. All in percentages of the chart;
        // right: whether the price is on its right half
        public record Step(String side, long price, long qty, long total, double left, double width, double height, boolean right) {}
        public record Tick(String price, double left) {}
        public record QtyTick(String qty, double bottom) {}

        static final double WIDTH = 1000, HEIGHT = 200;
        // As a fraction of the mid price, and at least this many ticks for low prices
        static final double MAX_RANGE = 0.1, MIN_TICKS = 5;

        // In how many parts each side is, at most: with more it would be a curve and could not be pointed at
        static final int MAX_STEPS = 25;

        static DepthChart of(MarketData.Depth depth, int decimals) {
            var bids = rows(depth.bids());
            var asks = rows(depth.asks());
            if (bids.isEmpty() && asks.isEmpty()) {
                return new DepthChart(true, "", "", "", "", 0, 0, List.of(), List.of(), List.of());
            }
            // Centered on the mid price and wide enough for nearly all the quantity, but no further than MAX_RANGE:
            // otherwise a single order far away would flatten the rest
            double bestBid = (bids.isEmpty() ? asks : bids).getFirst().price();
            double bestAsk = (asks.isEmpty() ? bids : asks).getFirst().price();
            double mid = (bestBid + bestAsk) / 2;
            double furthest = Math.max(
                bids.isEmpty() ? 0 : mid - end(bids),
                asks.isEmpty() ? 0 : end(asks) - mid);
            double limit = Math.max(MIN_TICKS, Math.max(mid * MAX_RANGE, (bestAsk - bestBid) * 2));
            // In round steps, so the scale does not change each time the book does
            double step = Rounding.step(Math.min(limit, furthest) / 10);
            // Half a step more, which is what the center may be off
            double range = Math.ceil(Math.min(limit, furthest) / step + 0.5) * step;
            double center = Math.round(mid / step) * step;
            long low = (long) Math.max(0, Math.floor(center - range));
            long high = (long) Math.ceil(center + range);
            long group = (long) Rounding.step(range / MAX_STEPS);
            bids = rows(grouped(depth.bids().stream().filter(l -> l.price() >= low).toList(), group, false));
            asks = rows(grouped(depth.asks().stream().filter(l -> l.price() <= high).toList(), group, true));
            long maxDepth = Math.max(bids.isEmpty() ? 0 : bids.getLast().total(), asks.isEmpty() ? 0 : asks.getLast().total());

            var scale = new Scale(low, high, maxDepth);
            var bid = steps(bids, scale, low);
            var ask = steps(asks, scale, high);

            double spreadX = 0, spreadWidth = 0;
            if (!bids.isEmpty() && !asks.isEmpty()) {
                spreadX = scale.x((long) bestBid);
                spreadWidth = scale.x((long) bestAsk) - spreadX;
            }
            var hover = new ArrayList<Step>();
            addSteps(hover, "bid", bids, scale, low);
            addSteps(hover, "ask", asks, scale, high);
            return new DepthChart(false, bid.area, bid.line, ask.area, ask.line, spreadX, spreadWidth,
                hover, ticks(scale, decimals), qtyTicks(scale));
        }

        // The price up to which nearly all the quantity of a side is
        private static long end(List<Row> rows) {
            double enough = rows.getLast().total() * 0.98;
            return rows.stream().filter(r -> r.total() >= enough).findFirst().orElseThrow().price();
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
        private static List<Tick> ticks(Scale scale, int decimals) {
            int length = Format.price(scale.high, decimals).length();
            int max = length <= 7 ? 10 : length <= 11 ? 6 : 2;
            var ticks = new ArrayList<Tick>();
            double step = Rounding.step((double) (scale.high - scale.low) / max);
            for (double price = Math.ceil(scale.low / step) * step; price <= scale.high; price += step) {
                var left = percent(scale.x((long) price), WIDTH);
                // Those at the ends would be cut
                if (left >= 4 && left <= 96) ticks.add(new Tick(Format.price((long) price, decimals), left));
            }
            return ticks;
        }

        // Round quantities; one at the top would be cut
        private static List<QtyTick> qtyTicks(Scale scale) {
            var ticks = new ArrayList<QtyTick>();
            double step = Rounding.step(scale.top() / 4);
            for (double qty = step; qty <= scale.top() * 0.9; qty += step) {
                ticks.add(new QtyTick(Format.number((long) qty), percent(qty, scale.top())));
            }
            return ticks;
        }

        private record Scale(long low, long high, long maxDepth) {
            // Grouped, a price may be a bit further than the ends
            double x(long price) {
                return round((Math.clamp(price, low, high) - low) * WIDTH / (high - low));
            }

            // Some room above the deepest side
            double top() {
                return Rounding.up(maxDepth * 1.1);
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
