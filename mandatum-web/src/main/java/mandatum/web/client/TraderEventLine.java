package mandatum.web.client;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import tools.jackson.databind.JsonNode;

import mandatum.web.view.Format;

// A trader event as shown on the pages, or several fills of an order; tradeId is null unless it is a single fill
public record TraderEventLine(Instant time, String type, String label, String symbol, long orderId, Long tradeId, String text) {
    // An order may trade in hundreds of parts: those with no other event of the order in between are one line,
    // at the time of the last. changes: newest first
    static List<TraderEventLine> of(List<JsonNode> changes) {
        var lines = new ArrayList<List<JsonNode>>();
        var fills = new HashMap<Long, List<JsonNode>>();
        for (var change : changes) {
            var e = change.get("event");
            long orderId = e.path("orderId").asLong();
            if (!e.has("fill")) {
                fills.remove(orderId);
                lines.add(List.of(change));
            } else if (fills.containsKey(orderId)) {
                fills.get(orderId).add(change);
            } else {
                var line = new ArrayList<>(List.of(change));
                fills.put(orderId, line);
                lines.add(line);
            }
        }
        return lines.stream().map(l -> l.size() == 1 ? of(l.getFirst()) : ofFills(l)).toList();
    }

    private static TraderEventLine ofFills(List<JsonNode> changes) {
        var last = of(changes.getFirst());
        long qty = 0;
        var value = BigDecimal.ZERO;
        for (var change : changes) {
            var fill = change.get("event").get("fill");
            qty += fill.get("qty").asLong();
            value = value.add(BigDecimal.valueOf(fill.get("price").asLong()).multiply(BigDecimal.valueOf(fill.get("qty").asLong())));
        }
        var average = value.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP);
        return new TraderEventLine(last.time, last.type, last.label, last.symbol, last.orderId, null,
            Format.number(qty) + " @ " + Format.decimal(average) + " average in " + Format.number((long) changes.size()) + " trades"
                + left(changes.getFirst().get("event")));
    }

    // change: the event and its time
    static TraderEventLine of(JsonNode change) {
        var time = Instant.parse(change.get("time").asString());
        var e = change.get("event");
        var type = e.get("type").asString();
        var tradeId = e.has("tradeId") ? e.get("tradeId").asLong() : null;
        var label = type.equals("Filled") && e.get("remaining").asLong() > 0 ? "Partially filled" : Format.event(type);
        return new TraderEventLine(time, type, label, e.path("symbol").asString(), e.path("orderId").asLong(), tradeId, describe(type, e));
    }

    private static String describe(String type, JsonNode e) {
        return switch (type) {
            case "Submitted" -> Format.side(e.get("order").get("side").asString()) + " " + qtyAtPrice(e.get("order").get("limit"));
            case "Filled" -> qtyAtPrice(e.get("fill")) + left(e);
            case "Reduced" -> "to " + Format.number(e.get("remaining").asLong());
            case "Canceled" -> Format.number(e.get("remaining").asLong()) + " unfilled"
                + (e.get("reason").asString().equals("SELF_TRADE") ? ", to avoid trading with your own newer order" : "");
            case "Rejected", "CancelRejected", "ReduceRejected" -> Format.reason(e.get("reason").asString());
            default -> "";
        };
    }

    private static String left(JsonNode fill) {
        long remaining = fill.get("remaining").asLong();
        return remaining > 0 ? ", " + Format.number(remaining) + " left" : "";
    }

    private static String qtyAtPrice(JsonNode pq) {
        return Format.number(pq.get("qty").asLong()) + " @ " + Format.number(pq.get("price").asLong());
    }
}
