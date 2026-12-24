package mandatum.web.view;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import mandatum.web.client.MarketData;
import mandatum.web.client.NewOrder;
import mandatum.web.client.OpenOrder;

// What would happen to an order with the book as it is now. refusal: null if it would trade or stay; waiting: for its
// trigger; average: of the part that trades, null if none does; several: whether it trades at more than one price;
// total: with the rest at the order's price, if it stays on the book, or null if it is not known
public record OrderEstimate(NewOrder order, String refusal, boolean waiting, long traded, BigDecimal average, boolean several, long rest, BigDecimal total) {
    // last: the price of the last trade, null if there is none; own: the trader's open orders, which are canceled instead of traded with
    public static OrderEstimate of(MarketData.Depth depth, Long last, List<OpenOrder> own, NewOrder order) {
        if (order.expiresAt() != null && !order.expiresAt().isAfter(Instant.now())) {
            return new OrderEstimate(order, "Rejected: it has already expired", false, 0, null, false, 0, null);
        }
        if (order.trigger() != null && (last == null || !order.trigger().firesAt(last))) {
            return new OrderEstimate(order, null, true, 0, null, false, order.qty(),
                order.price() == null ? null : BigDecimal.valueOf(order.price()).multiply(BigDecimal.valueOf(order.qty())));
        }
        var levels = order.side().equals("BUY") ? depth.asks() : depth.bids();
        Map<Long, Long> ownQtys = own.stream().filter(o -> !o.waiting() && !o.side().equals(order.side()))
            .collect(Collectors.groupingBy(OpenOrder::price, Collectors.summingLong(OpenOrder::remaining)));
        long left = order.qty();
        int prices = 0;
        var value = BigDecimal.ZERO;
        for (var level : levels) {
            if (left == 0 || !order.accepts(level.price())) break;
            long traded = Math.min(left, level.qty() - ownQtys.getOrDefault(level.price(), 0L));
            if (traded <= 0) continue;
            left -= traded;
            prices++;
            value = value.add(BigDecimal.valueOf(level.price()).multiply(BigDecimal.valueOf(traded)));
        }
        long traded = order.qty() - left;

        String reason = null;
        if (!order.canTake() && !levels.isEmpty() && order.accepts(levels.getFirst().price())) reason = "it would trade now";
        else if (traded < order.minFill()) reason = "only " + Format.number(traded) + " can trade now";
        var refusal = reason == null ? null : (order.trigger() == null ? "Rejected: " : "Canceled: ") + reason;
        // It is accepted, but all of it is canceled
        if (refusal == null && traded == 0 && !order.canMake()) refusal = "Canceled: nothing trades now";

        var average = traded == 0 ? null : value.divide(BigDecimal.valueOf(traded), MathContext.DECIMAL128);
        var resting = order.canMake() ? BigDecimal.valueOf(order.price()).multiply(BigDecimal.valueOf(left)) : BigDecimal.ZERO;
        return new OrderEstimate(order, refusal, false, traded, average, prices > 1, left, value.add(resting));
    }
}
