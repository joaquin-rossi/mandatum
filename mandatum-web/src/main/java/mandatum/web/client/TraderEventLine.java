package mandatum.web.client;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;

import tools.jackson.databind.JsonNode;

import mandatum.web.view.Format;

// A trader event as shown on the pages, or several fills of an order; tradeId is null unless it is a single fill.
// changes: the event, or the fills, newest first
public record TraderEventLine(Instant time, String type, String label, String symbol, long orderId, Long tradeId, List<JsonNode> changes) {
    static TraderEventLine of(List<JsonNode> changes) {
        var last = changes.getFirst();
        var e = last.get("event");
        var type = e.get("type").asString();
        var tradeId = e.has("tradeId") && changes.size() == 1 ? e.get("tradeId").asLong() : null;
        var label = type.equals("Filled") && e.get("remaining").asLong() > 0 ? "Partially filled" : Format.event(type);
        return new TraderEventLine(Instant.parse(last.get("time").asString()), type, label, e.path("symbol").asString(), e.path("orderId").asLong(), tradeId, changes);
    }

    // decimals: those of the symbol's prices
    public String text(int decimals) {
        return changes.size() == 1 ? describe(type, changes.getFirst().get("event"), decimals) : describeFills(decimals);
    }

    private String describeFills(int decimals) {
        long qty = 0;
        var value = BigDecimal.ZERO;
        for (var change : changes) {
            var fill = change.get("event").get("fill");
            qty += fill.get("qty").asLong();
            value = value.add(BigDecimal.valueOf(fill.get("price").asLong()).multiply(BigDecimal.valueOf(fill.get("qty").asLong())));
        }
        var average = value.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP);
        return Format.number(qty) + " @ " + Format.average(average, decimals) + " average in " + Format.number((long) changes.size()) + " trades"
            + left(changes.getFirst().get("event"));
    }

    private static String describe(String type, JsonNode e, int decimals) {
        return switch (type) {
            case "Submitted" -> Format.side(e.get("order").get("side").asString()) + " " + (e.get("order").get("price").isNull()
                ? Format.number(e.get("order").get("qty").asLong()) + " at any price" : qtyAtPrice(e.get("order"), decimals));
            case "Filled" -> qtyAtPrice(e.get("fill"), decimals) + left(e);
            case "Reduced" -> "to " + Format.number(e.get("remaining").asLong());
            case "Canceled" -> Format.number(e.get("remaining").asLong()) + " unfilled"
                + switch (e.get("reason").asString()) {
                    case "SELF_TRADE" -> ", to avoid trading with your own newer order";
                    case "CANNOT_MAKE" -> ", as it could not stay on the book";
                    case "EXPIRED" -> ", as it expired";
                    default -> "";
                };
            case "Rejected", "CancelRejected", "ReduceRejected" -> Format.reason(e.get("reason").asString());
            default -> "";
        };
    }

    private static String left(JsonNode fill) {
        long remaining = fill.get("remaining").asLong();
        return remaining > 0 ? ", " + Format.number(remaining) + " left" : "";
    }

    private static String qtyAtPrice(JsonNode pq, int decimals) {
        return Format.number(pq.get("qty").asLong()) + " @ " + Format.price(pq.get("price").asLong(), decimals);
    }
}
