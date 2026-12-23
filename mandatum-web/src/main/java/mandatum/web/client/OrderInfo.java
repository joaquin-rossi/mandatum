package mandatum.web.client;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;

// averagePrice is null until the order trades
public record OrderInfo(long orderId, String symbol, String side, long price, long qty, String status,
                        long filled, long remaining, BigDecimal averagePrice, List<TraderEventLine> events) {
    static OrderInfo of(JsonNode o) {
        var changes = new ArrayList<JsonNode>();
        var value = BigDecimal.ZERO;
        for (var change : o.get("changes")) {
            var event = change.get("event");
            changes.add(change);
            if (event.has("fill")) {
                var fill = event.get("fill");
                value = value.add(BigDecimal.valueOf(fill.get("price").asLong()).multiply(BigDecimal.valueOf(fill.get("qty").asLong())));
            }
        }
        var lines = new EventLines(Integer.MAX_VALUE);
        changes.reversed().forEach(lines::add);
        long filled = o.get("filled").asLong();
        var limit = o.get("order").get("limit");
        return new OrderInfo(o.get("orderId").asLong(), o.get("symbol").asString(), o.get("order").get("side").asString(),
            limit.get("price").asLong(), limit.get("qty").asLong(), o.get("status").asString(), filled, o.get("remaining").asLong(),
            filled == 0 ? null : value.divide(BigDecimal.valueOf(filled), 2, RoundingMode.HALF_UP),
            lines.lines());
    }

    // Reduced while open; canceled once closed
    public long unfilled() {
        return qty - filled - remaining;
    }

    public boolean isOpen() {
        return status.equals("OPEN");
    }
}
