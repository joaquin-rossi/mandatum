package mandatum.web.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

import lombok.RequiredArgsConstructor;

// Trader events as lines, added newest first. An order may trade in hundreds of parts: those with no other
// event of the order in between are one line, at the time of the last.
@RequiredArgsConstructor
class EventLines {
    private final int max;
    private final List<List<JsonNode>> lines = new ArrayList<>();
    private final Map<Long, List<JsonNode>> fills = new HashMap<>();

    // False if it needs another line and there are as many as the maximum
    boolean add(JsonNode change) {
        var event = change.get("event");
        long orderId = event.path("orderId").asLong();
        var line = event.has("fill") ? fills.get(orderId) : null;
        if (line == null) {
            if (lines.size() == max) return false;
            line = new ArrayList<>();
            lines.add(line);
        }
        line.add(change);
        if (event.has("fill")) fills.put(orderId, line);
        else fills.remove(orderId);
        return true;
    }

    List<TraderEventLine> lines() {
        return lines.stream().map(TraderEventLine::of).toList();
    }
}
