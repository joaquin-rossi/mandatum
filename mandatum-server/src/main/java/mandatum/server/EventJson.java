package mandatum.server;

import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import mandatum.TraderUpdate;

import lombok.RequiredArgsConstructor;

// A message or event as a JSON object with its class name in a "type" field
@Component
@RequiredArgsConstructor
public class EventJson {
    private final JsonMapper mapper;

    public ObjectNode toJson(Object message) {
        if (message instanceof TraderUpdate u) return toJson(u);
        ObjectNode node = mapper.createObjectNode();
        node.put("type", message.getClass().getSimpleName());
        node.setAll((ObjectNode) mapper.valueToTree(message));
        return node;
    }

    private ObjectNode toJson(TraderUpdate update) {
        var node = mapper.createObjectNode().put("type", type(update));
        if (update.id() != null) node.put("id", update.id());
        if (update.time() != null) node.put("time", update.time().toString());
        if (update.event() != null) node.setAll((ObjectNode) mapper.valueToTree(update.event()));
        return node;
    }

    // Live: what follows happens from now on
    public static String type(TraderUpdate update) {
        return update.event() == null ? "Live" : update.event().getClass().getSimpleName();
    }
}
