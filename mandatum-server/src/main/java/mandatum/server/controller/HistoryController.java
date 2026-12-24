package mandatum.server.controller;

import java.io.IOException;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.databind.JsonNode;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.servlet.http.HttpServletResponse;

import mandatum.Candle;
import mandatum.EventFilter;
import mandatum.Exchange;
import mandatum.ExchangeHistory;
import mandatum.Order;
import mandatum.OrderDetails;
import mandatum.OwnTrade;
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

    private static final int MAX_LIMIT = 500, MAX_OWN_TRADES = 1000;
    @SuppressWarnings("unchecked")
    private static final Map<String, Class<? extends TraderEvent>> EVENT_TYPES = Arrays.stream(TraderEvent.class.getPermittedSubclasses())
        .filter(c -> c != TraderEvent.Open.class)
        .collect(Collectors.toMap(Class::getSimpleName, c -> (Class<? extends TraderEvent>) c));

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

    @GetMapping("/trades")
    @Operation(summary = "The user's own trades in a symbol", description = "Newest first, up to 1000")
    public List<OwnTrade> ownTrades(@RequestParam String symbol, @RequestParam Instant from, @RequestParam(defaultValue = "50") int limit, Principal principal) {
        if (!exchange.symbols().contains(symbol)) throw new UnknownSymbolException(symbol);
        return history.ownTrades(principal.getName(), symbol, from, Math.clamp(limit, 1, MAX_OWN_TRADES));
    }

    @GetMapping(path = "/trades.csv", produces = "text/csv")
    @Operation(summary = "The user's own trades of a day (UTC)", description = """
        As CSV. The prices are in the smallest unit of the symbol. If the day is not over, those made so far.
        410 if the day was deleted.""")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "text/csv", schema = @Schema(type = "string")))
    public void ownTrades(@RequestParam LocalDate day, Principal principal, HttpServletResponse response) throws IOException {
        var csv = Csv.start(response, "trades-" + day + ".csv", "trade_id", "time", "symbol", "side", "qty", "price", "order_id", "taker");
        history.ownTrades(principal.getName(), day, t -> csv.row(t.tradeId(), t.time(), t.symbol(), t.side(), t.fill().qty(), t.fill().price(), t.orderId(), t.taker()));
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
        Newest first, those before the one with the given id, in a symbol or in all of them. types: Submitted, Filled, Reduced, Triggered, Replaced, Canceled,
        Rejected, CancelRejected, ReduceRejected, ReplaceRejected; all when missing. With after, oldest first and those after it: 400 if there
        is no such event, 410 if its day was deleted.""")
    public List<ChangeResponse> activity(@RequestParam(defaultValue = "50") int limit, @RequestParam(required = false) Long before,
                                         @RequestParam(required = false) Long after, @RequestParam(required = false) String symbol,
                                         @RequestParam(required = false) List<String> types, Principal principal) {
        if (after != null && (before != null || symbol != null || types != null)) throw new IllegalArgumentException("after goes alone");
        int max = Math.clamp(limit, 1, MAX_LIMIT);
        if (after != null) return responses(history.eventsAfter(principal.getName(), after, max));
        return responses(history.events(principal.getName(), new EventFilter(symbol, types(types)), before == null ? Long.MAX_VALUE : before, max));
    }

    private static Set<Class<? extends TraderEvent>> types(List<String> names) {
        if (names == null) return Set.of();
        return names.stream().map(name -> {
            var type = EVENT_TYPES.get(name);
            if (type == null) throw new IllegalArgumentException("Unknown event type: " + name + ", expected one of " + EVENT_TYPES.keySet());
            return type;
        }).collect(Collectors.toSet());
    }

    OrderResponse response(OrderDetails o) {
        return new OrderResponse(o.orderId(), o.symbol(), o.order(), o.status(), o.filled(), o.remaining(), o.price(), responses(o.changes()));
    }

    private List<ChangeResponse> responses(List<OrderDetails.Change> changes) {
        return changes.stream()
            .map(c -> new ChangeResponse(c.id(), c.time(), json.toJson(c.event())))
            .toList();
    }
}
