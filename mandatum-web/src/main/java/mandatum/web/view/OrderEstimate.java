package mandatum.web.view;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import mandatum.web.client.MarketData;
import mandatum.web.client.OpenOrder;

// What would happen to an order with the book as it is now. average: of the part that trades, null if none does;
// several: whether it trades at more than one price; total: with the rest at the order's price
public record OrderEstimate(long traded, BigDecimal average, boolean several, long rest, long price, BigDecimal total) {
    // own: the trader's open orders, which are canceled instead of traded with
    public static OrderEstimate of(MarketData.Depth depth, List<OpenOrder> own, String side, long price, long qty) {
        boolean buy = side.equals("BUY");
        Map<Long, Long> ownQtys = own.stream().filter(o -> !o.side().equals(side))
            .collect(Collectors.groupingBy(OpenOrder::price, Collectors.summingLong(OpenOrder::remaining)));
        long left = qty;
        int prices = 0;
        var value = BigDecimal.ZERO;
        for (var level : buy ? depth.asks() : depth.bids()) {
            if (left == 0 || (buy ? level.price() > price : level.price() < price)) break;
            long traded = Math.min(left, level.qty() - ownQtys.getOrDefault(level.price(), 0L));
            if (traded <= 0) continue;
            left -= traded;
            prices++;
            value = value.add(BigDecimal.valueOf(level.price()).multiply(BigDecimal.valueOf(traded)));
        }
        long traded = qty - left;
        return new OrderEstimate(traded, traded == 0 ? null : value.divide(BigDecimal.valueOf(traded), MathContext.DECIMAL128), prices > 1,
            left, price, value.add(BigDecimal.valueOf(price).multiply(BigDecimal.valueOf(left))));
    }
}
