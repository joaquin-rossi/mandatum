package mandatum.server.controller;

import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.databind.JsonNode;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

import mandatum.Candle;
import mandatum.Exchange;
import mandatum.ExchangeHistory;
import mandatum.Order;
import mandatum.OrderDetails;
import mandatum.Position;
import mandatum.TradeDetails;
import mandatum.TraderEvent;
import mandatum.UnknownSymbolException;
import mandatum.server.EventJson;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@Tag(name = "History")
public class HistoryController {
    // order: as it was sent
    public record OrderResponse(long orderId, String symbol, Order order, OrderDetails.Status status,
                                long filled, long remaining, @Schema(description = "The current one, null for any") Long price, List<ChangeResponse> changes) {}
    public record ChangeResponse(long id, Instant time, JsonNode event) {}

    private static final int MAX_LIMIT = 500;

    private final Exchange exchange;
    private final ExchangeHistory history;
    private final EventJson json;

    @GetMapping("/orders")
    @Operation(summary = "The open orders, with their current terms", description = "Those with a trigger are waiting for it. The others are on the book")
    public List<TraderEvent.Open> openOrders(Principal principal) {
        return history.openOrders(principal.getName());
    }

    @GetMapping("/positions")
    @Operation(summary = "What was bought minus what was sold in each symbol")
    public List<Position> positions(Principal principal) {
        return history.positions(principal.getName());
    }

    // 404 also for other participants' orders, so their existence is not revealed
    @GetMapping("/orders/{orderId}")
    @Operation(summary = "An order and everything that happened to it")
    public ResponseEntity<OrderResponse> order(@PathVariable long orderId, Principal principal) {
        return ResponseEntity.of(history.order(principal.getName(), orderId).map(this::response));
    }

    @GetMapping("/trades/{tradeId}")
    @Operation(summary = "A trade, with the user's own orders in it")
    public ResponseEntity<TradeDetails> trade(@PathVariable long tradeId, Principal principal) {
        return ResponseEntity.of(history.trade(principal.getName(), tradeId));
    }

    @GetMapping("/symbols/{symbol}/trades")
    @Operation(summary = "The last trades of a symbol, newest first")
    public List<TradeDetails> trades(@PathVariable String symbol, @RequestParam(defaultValue = "20") int limit, Principal principal) {
        var participant = principal == null ? null : principal.getName();
        if (!exchange.symbols().contains(symbol)) throw new UnknownSymbolException(symbol);
        return history.trades(participant, symbol, Math.clamp(limit, 1, MAX_LIMIT));
    }

    @GetMapping("/symbols/{symbol}/candles")
    @Operation(summary = "One candle per interval with trades, oldest first")
    public List<Candle> candles(@PathVariable String symbol, @RequestParam int seconds, @RequestParam Instant from) {
        if (!exchange.symbols().contains(symbol)) throw new UnknownSymbolException(symbol);
        if (seconds < 1) throw new IllegalArgumentException("The seconds must be greater than 0");
        return history.candles(symbol, Duration.ofSeconds(seconds), from);
    }

    @GetMapping("/activity")
    @Operation(summary = "The user's own events", description = """
        Newest first, those before the one with the given id, in a symbol or in all of them. With after, oldest first and those after it: 400 if there
        is no such event, 410 if its day was deleted.""")
    public List<ChangeResponse> activity(@RequestParam(defaultValue = "50") int limit, @RequestParam(required = false) Long before,
                                         @RequestParam(required = false) Long after, @RequestParam(required = false) String symbol, Principal principal) {
        if (after != null && (before != null || symbol != null)) throw new IllegalArgumentException("after goes alone");
        int max = Math.clamp(limit, 1, MAX_LIMIT);
        if (after != null) return responses(history.eventsAfter(principal.getName(), after, max));
        return responses(history.events(principal.getName(), symbol, before == null ? Long.MAX_VALUE : before, max));
    }

    private OrderResponse response(OrderDetails o) {
        return new OrderResponse(o.orderId(), o.symbol(), o.order(), o.status(), o.filled(), o.remaining(), o.price(), responses(o.changes()));
    }

    private List<ChangeResponse> responses(List<OrderDetails.Change> changes) {
        return changes.stream()
            .map(c -> new ChangeResponse(c.id(), c.time(), json.toJson(c.event())))
            .toList();
    }
}
