package mandatum.web.client;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;

// order: as it was sent; price: the current one, null for any; averagePrice is null until the order trades
public record OrderInfo(long orderId, NewOrder order, String status, long filled, long remaining, long canceled, Long price, BigDecimal averagePrice, List<TraderEventLine> events) {
    // What came of it so far
    public record Outcome(long filled, long canceled, boolean waiting) {
        // Without a trigger it is known from what traded when it entered
        public static Outcome of(NewOrder order, long filled) {
            return new Outcome(filled, order.canMake() ? 0 : order.qty() - filled, false);
        }
    }

    public Outcome outcome() {
        return new Outcome(filled, canceled, status.equals("WAITING"));
    }

    static OrderInfo of(JsonNode o) {
        var changes = new ArrayList<JsonNode>();
        var value = BigDecimal.ZERO;
        long canceled = 0;
        for (var change : o.get("changes")) {
            var event = change.get("event");
            changes.add(change);
            if (event.get("type").asString().equals("Canceled")) canceled = event.get("remaining").asLong();
            if (event.has("fill")) {
                var fill = event.get("fill");
                value = value.add(BigDecimal.valueOf(fill.get("price").asLong()).multiply(BigDecimal.valueOf(fill.get("qty").asLong())));
            }
        }
        var lines = new EventLines(Integer.MAX_VALUE);
        changes.reversed().forEach(lines::add);
        long filled = o.get("filled").asLong();
        return new OrderInfo(o.get("orderId").asLong(), order(o.get("symbol").asString(), o.get("order")), o.get("status").asString(), filled, o.get("remaining").asLong(),
            canceled, number(o.get("price")),
            filled == 0 ? null : value.divide(BigDecimal.valueOf(filled), 2, RoundingMode.HALF_UP),
            lines.lines());
    }

    private static NewOrder order(String symbol, JsonNode o) {
        var expiresAt = o.get("expiresAt");
        var trigger = o.get("trigger");
        return new NewOrder(symbol, o.get("side").asString(), o.get("qty").asLong(), number(o.get("price")), o.get("canTake").asBoolean(),
            o.get("canMake").asBoolean(), o.get("minFill").asLong(), expiresAt.isNull() ? null : Instant.parse(expiresAt.asString()),
            trigger.isNull() ? null : new NewOrder.Trigger(number(trigger.get("above")), number(trigger.get("below"))));
    }

    private static Long number(JsonNode n) {
        return n.isNull() ? null : n.asLong();
    }

    public String symbol() {
        return order.symbol();
    }

    // With the changes made to it
    public long qty() {
        return status.equals("REJECTED") ? order.qty() : filled + remaining + canceled;
    }

    public boolean isOpen() {
        return status.equals("OPEN") || status.equals("WAITING");
    }
}
