package mandatum.web.client;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import tools.jackson.databind.JsonNode;

import mandatum.web.view.Format;
import mandatum.web.view.Tone;
import mandatum.web.view.Unit;

import lombok.RequiredArgsConstructor;

// What to tell a trader about their orders, one notice per order. Not what was asked for: sending, changing or
// canceling an order already answers with what came of it.
@RequiredArgsConstructor
public class OrderNotices {
    // orderId: null when they are too many to tell one by one; text: goes after the order
    public record Notice(Long orderId, String text, String css) {}

    private static final int MAX = 3;

    private static class Changes {
        String symbol;
        boolean triggered;
        long traded;
        long remaining;
        BigDecimal value = BigDecimal.ZERO;
        String canceled;
    }

    private final Function<String, Unit> units;
    private final Map<Long, Changes> pending = new LinkedHashMap<>();
    // The orders sent or changed in the last operation. All its events have the same time
    private final Set<Long> asked = new HashSet<>();
    private String askedAt = "";

    public void add(JsonNode e) {
        var type = e.get("type").asString();
        long orderId = e.path("orderId").asLong();
        var time = e.path("time").asString();
        if (!time.equals(askedAt)) asked.clear();
        switch (type) {
            case "Submitted", "Replaced" -> {
                askedAt = time;
                asked.add(orderId);
            }
            case "Triggered" -> {
                if (!asked.contains(orderId)) changes(e, orderId).triggered = true;
            }
            case "Filled" -> {
                if (asked.contains(orderId)) return;
                var changes = changes(e, orderId);
                long qty = e.get("fill").get("qty").asLong();
                changes.traded += qty;
                changes.value = changes.value.add(BigDecimal.valueOf(e.get("fill").get("price").asLong()).multiply(BigDecimal.valueOf(qty)));
                changes.remaining = e.get("remaining").asLong();
            }
            case "Canceled" -> {
                var reason = e.get("reason").asString();
                if (asked.contains(orderId) || reason.equals("REQUESTED") || (reason.equals("SELF_TRADE") && !asked.isEmpty())) return;
                var changes = changes(e, orderId);
                changes.remaining = e.get("remaining").asLong();
                changes.canceled = TraderEventLine.because(reason);
            }
            default -> {}
        }
    }

    private Changes changes(JsonNode e, long orderId) {
        var changes = pending.computeIfAbsent(orderId, id -> new Changes());
        changes.symbol = e.get("symbol").asString();
        return changes;
    }

    public boolean isEmpty() {
        return pending.isEmpty();
    }

    public List<Notice> take() {
        var notices = pending.size() > MAX ? List.of(new Notice(null, "changed", Tone.INFO.css()))
            : pending.entrySet().stream().map(o -> new Notice(o.getKey(), describe(o.getValue()), tone(o.getValue()).css())).toList();
        pending.clear();
        return notices;
    }

    private static Tone tone(Changes c) {
        return c.canceled != null ? Tone.WARNING : c.traded > 0 ? Tone.OK : Tone.INFO;
    }

    private String describe(Changes c) {
        var text = c.triggered ? "was triggered" : "";
        var left = Format.number(c.remaining);
        if (c.traded > 0) {
            var price = c.value.divide(BigDecimal.valueOf(c.traded), 2, RoundingMode.HALF_UP);
            text += (c.triggered ? ", " : "") + "traded " + Format.number(c.traded) + " " + c.symbol + " @ " + Format.money(units.apply(c.symbol), price)
                + (c.canceled != null ? "" : c.remaining > 0 ? ", " + left + " left" : " and is filled");
        }
        if (c.canceled != null) text += (text.isEmpty() ? "" : " and ") + "was canceled: " + left + (c.traded > 0 ? "" : " " + c.symbol) + " unfilled" + c.canceled;
        return text;
    }
}
