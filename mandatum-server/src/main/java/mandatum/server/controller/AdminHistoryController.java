package mandatum.server.controller;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import mandatum.Exchange;
import mandatum.ExchangeHistory;
import mandatum.SymbolParticipant;
import mandatum.TradeReport;
import mandatum.UnknownSymbolException;

import lombok.RequiredArgsConstructor;

// What each participant did, for the admins
@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
@Tag(name = "Admin")
public class AdminHistoryController {
    public record ParticipantOrder(String participant, HistoryController.OrderResponse order) {}

    private final Exchange exchange;
    private final ExchangeHistory history;
    private final HistoryController histories;

    @GetMapping("/orders/{orderId}")
    @Operation(summary = "An order of any user, as in /orders/{orderId}, and whose it is")
    public ResponseEntity<ParticipantOrder> order(@PathVariable long orderId) {
        return ResponseEntity.of(history.participant(orderId)
            .flatMap(p -> history.order(p, orderId).map(o -> new ParticipantOrder(p, histories.response(o)))));
    }

    @GetMapping("/trades/{tradeId}")
    @Operation(summary = "A trade with both participants")
    public ResponseEntity<TradeReport> trade(@PathVariable long tradeId) {
        return ResponseEntity.of(history.trade(tradeId));
    }

    @GetMapping("/symbols/{symbol}/participants")
    @Operation(summary = "Who has open orders or a position in a symbol", description = "openBuy and openSell are what is left in their open orders")
    public List<SymbolParticipant> participants(@PathVariable String symbol) {
        if (!exchange.symbols().contains(symbol)) throw new UnknownSymbolException(symbol);
        return history.participants(symbol);
    }
}
