package mandatum.server;

import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import lombok.RequiredArgsConstructor;

// A message or event as a JSON object with its class name in a "type" field
@Component
@RequiredArgsConstructor
public class EventJson {
    private final JsonMapper mapper;

    public ObjectNode toJson(Object message) {
        ObjectNode node = mapper.createObjectNode();
        node.put("type", message.getClass().getSimpleName());
        node.setAll((ObjectNode) mapper.valueToTree(message));
        return node;
    }
}
