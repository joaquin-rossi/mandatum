package mandatum.server.controller;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.json.JsonMapper;

import mandatum.Exchange;
import mandatum.HistoryGoneException;
import mandatum.Side;
import mandatum.TraderConnection;
import mandatum.server.Connections;
import mandatum.server.EventJson;
import mandatum.server.OrderLoad;
import mandatum.server.Outbox;

import lombok.RequiredArgsConstructor;

// One websocket session = one trader connection. Every message, in both directions,
// is a JSON object with a "type" field.
@Component
@RequiredArgsConstructor
public class TraderWebSocketHandler extends TextWebSocketHandler {
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = Submit.class, name = "Submit"),
        @JsonSubTypes.Type(value = Cancel.class, name = "Cancel"),
        @JsonSubTypes.Type(value = CancelAll.class, name = "CancelAll"),
        @JsonSubTypes.Type(value = Reduce.class, name = "Reduce"),
        @JsonSubTypes.Type(value = Replace.class, name = "Replace"),
    })
    sealed interface Command {
        String requestId();
    }

    record Submit(String requestId, String symbol, Side side, Long qty, Long price, Boolean canTake, Boolean canMake, Long minFill, Instant expiresAt,
        OrderRequest.TriggerRequest trigger) implements Command {}
    record Cancel(String requestId, String symbol, long orderId) implements Command {}
    // symbol: null for all of them
    record CancelAll(String requestId, String symbol) implements Command {}
    record Reduce(String requestId, String symbol, long orderId, long qty) implements Command {}
    // qty, price: null for what does not change
    record Replace(String requestId, String symbol, long orderId, Long qty, Long price) implements Command {}

    record SubmitResult(String requestId, long orderId) {}
    record CancelResult(String requestId, boolean ok) {}
    record CancelAllResult(String requestId, List<Long> orderIds) {}
    record ReduceResult(String requestId, boolean ok) {}
    record ReplaceResult(String requestId, boolean ok) {}
    record CommandError(String requestId, String message) {}

    private static final String CONNECTION = "connection";
    private static final String OUT = "out";
    private static final String CLOSED = "closed";

    private final Exchange exchange;
    private final JsonMapper mapper;
    private final EventJson json;
    private final Connections connections;
    private final OrderLoad load;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        var connection = exchange.connectTrader(session.getPrincipal().getName());

        // Events and results share it, so an operation's events arrive before its result
        var out = new Outbox<Object>(message -> send(session, message), () -> close(session, "Client gone or too slow"));
        session.getAttributes().put(CONNECTION, connection);
        session.getAttributes().put(OUT, out);
        session.getAttributes().put(CLOSED, connections.openedWebSocket((Authentication) session.getPrincipal(), () -> close(session, "Not signed in any more")));
        try {
            // No command is read until what was missing is sent
            connection.follow(after(session), out.waitingHere()::accept);
        } catch (IllegalArgumentException | HistoryGoneException e) {
            close(session, e.getMessage());
            return;
        }

    }

    // The id of the last event the client got, null if there is none
    private static Long after(WebSocketSession session) {
        var after = UriComponentsBuilder.fromUri(session.getUri()).build().getQueryParams().getFirst("after");
        try {
            return after == null ? null : Long.valueOf(after);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("after must be the id of an event");
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        var connection = (TraderConnection) session.getAttributes().get(CONNECTION);
        var out = (Outbox<Object>) session.getAttributes().get(OUT);
        if (connection == null) return;

        Command command;
        try {
            command = mapper.readValue(message.getPayload(), Command.class);
        } catch (RuntimeException e) {
            out.add(new CommandError(null, "Invalid message: " + e.getMessage()));
            return;
        }

        try {
            switch (command) {
                case Submit s -> {
                    var order = new OrderRequest(s.symbol(), s.side(), s.qty(), s.price(), s.canTake(), s.canMake(), s.minFill(), s.expiresAt(), s.trigger()).order();
                    out.add(new SubmitResult(s.requestId(), load.measure(() -> connection.submit(s.symbol(), order)).orderId()));
                }
                case Cancel c -> out.add(new CancelResult(c.requestId(), connection.cancel(c.symbol(), c.orderId())));
                case CancelAll c -> out.add(new CancelAllResult(c.requestId(), c.symbol() == null ? connection.cancelAll() : connection.cancelAll(c.symbol())));
                case Reduce r -> out.add(new ReduceResult(r.requestId(), connection.reduce(r.symbol(), r.orderId(), r.qty())));
                case Replace r -> out.add(new ReplaceResult(r.requestId(), connection.replace(r.symbol(), r.orderId(), r.qty(), r.price()).rejection() == null));
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            out.add(new CommandError(command.requestId(), e.getMessage()));
        } catch (NullPointerException e) {
            // The message is the field's name
            out.add(new CommandError(command.requestId(), "Missing " + e.getMessage()));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        var connection = (TraderConnection) session.getAttributes().get(CONNECTION);
        if (connection != null) connection.disconnect();
        var out = (Outbox<?>) session.getAttributes().get(OUT);
        if (out != null) out.close();
        var closed = (Runnable) session.getAttributes().get(CLOSED);
        if (closed != null) closed.run();
    }

    private static void close(WebSocketSession session, String reason) {
        try {
            session.close(CloseStatus.POLICY_VIOLATION.withReason(reason));
        } catch (IOException e) {
            // Then it is already closed
        }
    }

    private void send(WebSocketSession session, Object message) throws IOException {
        session.sendMessage(new TextMessage(mapper.writeValueAsString(json.toJson(message))));
    }
}
