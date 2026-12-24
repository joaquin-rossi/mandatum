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
public class HistoryController {
    public record OrderResponse(long orderId, String symbol, Order order, OrderDetails.Status status,
                                long filled, long remaining, List<ChangeResponse> changes) {}
    public record ChangeResponse(long id, Instant time, JsonNode event) {}

    private static final int MAX_LIMIT = 500;

    private final Exchange exchange;
    private final ExchangeHistory history;
    private final EventJson json;

    @GetMapping("/orders")
    public List<TraderEvent.Open> openOrders(Principal principal) {
        return history.openOrders(principal.getName());
    }

    @GetMapping("/positions")
    public List<Position> positions(Principal principal) {
        return history.positions(principal.getName());
    }

    // 404 also for other participants' orders, so their existence is not revealed
    @GetMapping("/orders/{orderId}")
    public ResponseEntity<OrderResponse> order(@PathVariable long orderId, Principal principal) {
        return ResponseEntity.of(history.order(principal.getName(), orderId).map(this::response));
    }

    @GetMapping("/trades/{tradeId}")
    public ResponseEntity<TradeDetails> trade(@PathVariable long tradeId, Principal principal) {
        return ResponseEntity.of(history.trade(principal.getName(), tradeId));
    }

    @GetMapping("/symbols/{symbol}/trades")
    public List<TradeDetails> trades(@PathVariable String symbol, @RequestParam(defaultValue = "20") int limit, Principal principal) {
        var participant = principal == null ? null : principal.getName();
        if (!exchange.symbols().contains(symbol)) throw new UnknownSymbolException(symbol);
        return history.trades(participant, symbol, Math.clamp(limit, 1, MAX_LIMIT));
    }

    // from: e.g. 2026-01-02T10:00:00Z
    @GetMapping("/symbols/{symbol}/candles")
    public List<Candle> candles(@PathVariable String symbol, @RequestParam int seconds, @RequestParam Instant from) {
        if (!exchange.symbols().contains(symbol)) throw new UnknownSymbolException(symbol);
        if (seconds < 1) throw new IllegalArgumentException("The seconds must be greater than 0");
        return history.candles(symbol, Duration.ofSeconds(seconds), from);
    }

    // before: the id of an event, to get those older than it
    @GetMapping("/activity")
    public List<ChangeResponse> activity(@RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "" + Long.MAX_VALUE) long before,
                                         Principal principal) {
        return responses(history.events(principal.getName(), before, Math.clamp(limit, 1, MAX_LIMIT)));
    }

    private OrderResponse response(OrderDetails o) {
        return new OrderResponse(o.orderId(), o.symbol(), o.order(), o.status(), o.filled(), o.remaining(), responses(o.changes()));
    }

    private List<ChangeResponse> responses(List<OrderDetails.Change> changes) {
        return changes.stream()
            .map(c -> new ChangeResponse(c.id(), c.time(), json.toJson(c.event())))
            .toList();
    }
}
