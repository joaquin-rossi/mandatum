package mandatum.web.client;

import java.time.Instant;

import tools.jackson.databind.JsonNode;

import mandatum.web.view.Format;

// A trader event as shown on the pages; tradeId is null unless it is a fill
public record TraderEventLine(Instant time, String type, String label, String symbol, long orderId, Long tradeId, String text) {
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
            case "Filled" -> qtyAtPrice(e.get("fill")) + (e.get("remaining").asLong() > 0 ? ", " + Format.number(e.get("remaining").asLong()) + " left" : "");
            case "Reduced" -> "to " + Format.number(e.get("remaining").asLong());
            case "Canceled" -> Format.number(e.get("remaining").asLong()) + " unfilled"
                + (e.get("reason").asString().equals("SELF_TRADE") ? ", to avoid trading with your own newer order" : "");
            case "Rejected", "CancelRejected", "ReduceRejected" -> Format.reason(e.get("reason").asString());
            default -> "";
        };
    }

    private static String qtyAtPrice(JsonNode pq) {
        return Format.number(pq.get("qty").asLong()) + " @ " + Format.number(pq.get("price").asLong());
    }
}
