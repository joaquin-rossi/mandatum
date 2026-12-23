package mandatum.web.client;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

// A trader's websocket to mandatum-server, with the state built from its events
public class TraderSession implements WebSocket.Listener {
    public record OpenOrder(String symbol, long orderId, String side, long price, long remaining) {}
    // The command's answer plus the events received while it ran (e.g. a rejection)
    public record Outcome(JsonNode result, List<JsonNode> events) {
        public Optional<JsonNode> rejection() {
            return events.stream().filter(e -> e.get("type").asString().endsWith("Rejected")).findFirst();
        }

        // The user's own orders canceled because the submitted one would have traded with them
        public List<Long> selfTrades() {
            return events.stream()
                .filter(e -> e.get("type").asString().equals("Canceled") && e.get("reason").asString().equals("SELF_TRADE"))
                .map(e -> e.get("orderId").asLong())
                .toList();
        }
    }

    public static class CommandFailedException extends RuntimeException {
        public CommandFailedException(String message) {
            super(message);
        }
    }

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final String participant;
    private final JsonMapper mapper;
    private final Map<Long, OpenOrder> openOrders = new ConcurrentSkipListMap<>();
    private final Object commandLock = new Object();
    private final Map<String, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final StringBuilder partial = new StringBuilder();
    private volatile List<JsonNode> capture;
    private volatile WebSocket socket;
    private volatile String closedReason;

    private TraderSession(String participant, JsonMapper mapper) {
        this.participant = participant;
        this.mapper = mapper;
    }

    static TraderSession connect(HttpClient client, URI uri, String participant, String authorization, JsonMapper mapper) {
        var session = new TraderSession(participant, mapper);
        try {
            session.socket = client.newWebSocketBuilder()
                .header("Authorization", authorization)
                .connectTimeout(TIMEOUT)
                .buildAsync(uri, session)
                .get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            session.closedReason = "Interrupted";
        } catch (ExecutionException | TimeoutException e) {
            if (e.getCause() instanceof WebSocketHandshakeException h && h.getResponse().statusCode() == 401) {
                throw new MandatumClient.UnauthorizedException();
            }
            session.closedReason = "Could not connect to the exchange";
        }
        return session;
    }

    public String participant() {
        return participant;
    }

    public boolean isOpen() {
        return closedReason == null;
    }

    public String closedReason() {
        return closedReason;
    }

    public List<OpenOrder> openOrders() {
        return List.copyOf(openOrders.values());
    }

    public Outcome submit(String symbol, String side, long price, long qty) {
        var command = command("Submit").put("symbol", symbol).put("side", side).put("price", price).put("qty", qty);
        return send(command);
    }

    public Outcome cancel(String symbol, long orderId) {
        return send(command("Cancel").put("symbol", symbol).put("orderId", orderId));
    }

    public Outcome reduce(String symbol, long orderId, long qty) {
        return send(command("Reduce").put("symbol", symbol).put("orderId", orderId).put("qty", qty));
    }

    void close() {
        var s = socket;
        if (s != null) s.sendClose(WebSocket.NORMAL_CLOSURE, "logout");
        closed("Closed");
    }

    private ObjectNode command(String type) {
        return mapper.createObjectNode().put("type", type).put("requestId", UUID.randomUUID().toString());
    }

    // One command at a time: the exchange answers in order, so the events received
    // until the result belong to this command
    private Outcome send(ObjectNode command) {
        synchronized (commandLock) {
            return sendLocked(command);
        }
    }

    private Outcome sendLocked(ObjectNode command) {
        if (!isOpen()) throw new CommandFailedException("Not connected to the exchange: " + closedReason);

        var requestId = command.get("requestId").asString();
        var result = new CompletableFuture<JsonNode>();
        var captured = new ArrayList<JsonNode>();
        pending.put(requestId, result);
        capture = captured;
        try {
            socket.sendText(mapper.writeValueAsString(command), true).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            var answer = result.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            if (answer.get("type").asString().equals("CommandError")) {
                throw new CommandFailedException(answer.get("message").asString());
            }
            return new Outcome(answer, List.copyOf(captured));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CommandFailedException("Interrupted");
        } catch (ExecutionException | TimeoutException e) {
            throw new CommandFailedException("No answer from the exchange");
        } finally {
            pending.remove(requestId);
            capture = null;
        }
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            var message = mapper.readTree(partial.toString());
            partial.setLength(0);
            receive(message);
        }
        webSocket.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        closed(reason == null || reason.isBlank() ? "Connection closed (" + statusCode + ")" : reason);
        return null;
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        closed("Connection lost");
    }

    private void closed(String reason) {
        if (closedReason == null) closedReason = reason;
        pending.values().forEach(f -> f.completeExceptionally(new IllegalStateException(reason)));
    }

    private void receive(JsonNode message) {
        var requestId = message.get("requestId");
        if (requestId != null && !requestId.isNull()) {
            var future = pending.get(requestId.asString());
            if (future != null) future.complete(message);
            return;
        }
        var c = capture;
        if (c != null) c.add(message);
        apply(message);
    }

    private void apply(JsonNode e) {
        var type = e.get("type").asString();
        var symbol = e.path("symbol").asString();
        var orderId = e.path("orderId").asLong();
        switch (type) {
            case "Open" -> {
                var order = e.get("order");
                openOrders.put(orderId, new OpenOrder(symbol, orderId, e.get("side").asString(), order.get("price").asLong(), order.get("qty").asLong()));
            }
            case "Submitted" -> {
                var order = e.get("order");
                var limit = order.get("limit");
                openOrders.put(orderId, new OpenOrder(symbol, orderId, order.get("side").asString(), limit.get("price").asLong(), limit.get("qty").asLong()));
            }
            case "Filled" -> updateRemaining(orderId, e.get("remaining").asLong());
            case "Reduced" -> updateRemaining(orderId, e.get("remaining").asLong());
            case "Canceled" -> openOrders.remove(orderId);
            default -> {}
        }
    }

    private void updateRemaining(long orderId, long remaining) {
        if (remaining == 0) {
            openOrders.remove(orderId);
        } else {
            openOrders.computeIfPresent(orderId, (id, o) -> new OpenOrder(o.symbol(), id, o.side(), o.price(), remaining));
        }
    }
}
