package mandatum.web.client;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;

import tools.jackson.databind.JsonNode;

import mandatum.web.view.Format;
import mandatum.web.view.Unit;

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

    // unit: that of the symbol's prices
    public String text(Unit unit) {
        return changes.size() == 1 ? describe(type, changes.getFirst().get("event"), unit) : describeFills(unit);
    }

    private String describeFills(Unit unit) {
        long qty = 0;
        var value = BigDecimal.ZERO;
        for (var change : changes) {
            var fill = change.get("event").get("fill");
            qty += fill.get("qty").asLong();
            value = value.add(BigDecimal.valueOf(fill.get("price").asLong()).multiply(BigDecimal.valueOf(fill.get("qty").asLong())));
        }
        var average = value.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP);
        return Format.number(qty) + " @ " + Format.money(unit, average) + " average in " + Format.number((long) changes.size()) + " trades"
            + left(changes.getFirst().get("event"));
    }

    private static String describe(String type, JsonNode e, Unit unit) {
        return switch (type) {
            case "Submitted" -> Format.side(e.get("order").get("side").asString()) + " " + qtyAtPrice(e.get("order").get("qty"), e.get("order").get("price"), unit)
                + trigger(e.get("order").get("trigger"), unit);
            case "Replaced" -> "to " + qtyAtPrice(e.get("remaining"), e.get("price"), unit);
            case "Filled" -> qtyAtPrice(e.get("fill").get("qty"), e.get("fill").get("price"), unit) + left(e);
            case "Reduced" -> "to " + Format.number(e.get("remaining").asLong());
            case "Canceled" -> Format.number(e.get("remaining").asLong()) + " unfilled"
                + because(e.get("reason").asString());
            case "Rejected", "CancelRejected", "ReduceRejected", "ReplaceRejected" -> Format.reason(e.get("reason").asString());
            default -> "";
        };
    }

    static String because(String reason) {
        return switch (reason) {
            case "BY_EXCHANGE" -> ", by the exchange";
            case "SELF_TRADE" -> ", to avoid trading with your own newer order";
            case "CANNOT_MAKE" -> ", as it could not stay on the book";
            case "EXPIRED" -> ", as it expired";
            case "MIN_FILL" -> ", as less than its minimum could trade";
            case "WOULD_TAKE" -> ", as it would have traded on entry";
            default -> "";
        };
    }

    private static String left(JsonNode fill) {
        long remaining = fill.get("remaining").asLong();
        return remaining > 0 ? ", " + Format.number(remaining) + " left" : "";
    }

    private static String trigger(JsonNode t, Unit unit) {
        if (t.isNull()) return "";
        var trigger = new NewOrder.Trigger(t.get("above").isNull() ? null : t.get("above").asLong(), t.get("below").isNull() ? null : t.get("below").asLong());
        return ", after a trade at " + trigger.describe(unit);
    }

    private static String qtyAtPrice(JsonNode qty, JsonNode price, Unit unit) {
        return Format.number(qty.asLong()) + (price.isNull() ? " at any price" : " @ " + Format.money(unit, price.asLong()));
    }
}
