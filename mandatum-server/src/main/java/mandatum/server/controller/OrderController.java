package mandatum.server.controller;

import java.security.Principal;
import java.util.List;
import java.util.Locale;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

import mandatum.Exchange;
import mandatum.ExchangeHistory;
import mandatum.OrderDetails;
import mandatum.RejectReason;
import mandatum.SubmitResult;
import mandatum.server.OrderLoad;

import lombok.RequiredArgsConstructor;

// For clients that do not keep a websocket open
@RestController
@RequestMapping("/orders")
@RequiredArgsConstructor
@Tag(name = "Orders", description = "Each operation answers once it is recorded")
public class OrderController {
    public record SubmitResponse(
        long orderId,
        @Schema(description = "How much of it traded already")
        long filled,
        @Schema(description = "The user's older orders that were canceled because this one would have traded with them")
        List<Long> selfTrades
    ) {}
    public record CancelAllResponse(List<Long> orderIds) {}
    public record ReplaceRequest(
        @Schema(description = "What the order is left with, whatever it has traded. Missing for no change")
        Long qty,
        @Schema(description = "Missing for no change")
        Long price
    ) {}

    private final Exchange exchange;
    private final ExchangeHistory history;
    private final OrderLoad load;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Submit an order", description = "422 if it is rejected")
    public SubmitResponse submit(@RequestBody OrderRequest request, Principal principal) {
        try (var trader = exchange.connectTrader(principal.getName())) {
            var order = request.order();
            var result = load.measure(() -> trader.submit(request.symbol(), order));
            if (result.rejection() != null) {
                throw problem(HttpStatus.UNPROCESSABLE_CONTENT, "Order #" + result.orderId() + " rejected: " + describe(result.rejection()));
            }
            return response(result);
        }
    }

    private static SubmitResponse response(SubmitResult result) {
        return new SubmitResponse(result.orderId(), result.filled(), result.selfTrades());
    }

    private static String describe(RejectReason reason) {
        return switch (reason) {
            case MIN_FILL -> "less than the minimum can trade now";
            case WOULD_TAKE -> "it would trade now";
            case EXPIRED -> "it has already expired";
            case INVALID_QTY -> "invalid quantity";
            default -> reason.name().toLowerCase(Locale.ROOT).replace('_', ' ');
        };
    }

    @DeleteMapping
    @Operation(summary = "Cancel the open orders of a symbol, or all of them")
    public CancelAllResponse cancelAll(@RequestParam(required = false) String symbol, Principal principal) {
        try (var trader = exchange.connectTrader(principal.getName())) {
            return new CancelAllResponse(symbol == null ? trader.cancelAll() : trader.cancelAll(symbol));
        }
    }

    @DeleteMapping("/{orderId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Cancel an order", description = "409 if it is not open any more")
    public void cancel(@PathVariable long orderId, Principal principal) {
        var symbol = find(orderId, principal).symbol();
        try (var trader = exchange.connectTrader(principal.getName())) {
            if (!trader.cancel(symbol, orderId)) throw notOpen();
        }
    }

    @PatchMapping("/{orderId}")
    @Operation(summary = "Change the quantity or the price of an order", description = """
        In a single step, and it keeps its id. With only a lower quantity it keeps its priority too; otherwise it enters
        again: it may trade, and goes behind the other orders at its price.
        409 if it is not open any more. 422 if it is rejected, which leaves it as it was.""")
    public SubmitResponse replace(@PathVariable long orderId, @RequestBody ReplaceRequest request, Principal principal) {
        if (request.qty() == null && request.price() == null) throw new IllegalArgumentException("qty or price is required");
        var symbol = find(orderId, principal).symbol();
        try (var trader = exchange.connectTrader(principal.getName())) {
            var result = trader.replace(symbol, orderId, request.qty(), request.price());
            if (result.rejection() == RejectReason.UNKNOWN_ORDER) throw notOpen();
            if (result.rejection() != null) {
                throw problem(HttpStatus.UNPROCESSABLE_CONTENT, "Order #" + orderId + " not changed: " + describe(result.rejection()));
            }
            return response(result);
        }
    }

    // 404 also for other participants' orders, so their existence is not revealed
    private OrderDetails find(long orderId, Principal principal) {
        return history.order(principal.getName(), orderId)
            .orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "Order does not exist: " + orderId));
    }

    private static ErrorResponseException notOpen() {
        return problem(HttpStatus.CONFLICT, "The order is no longer open");
    }

    private static ErrorResponseException problem(HttpStatus status, String detail) {
        return new ErrorResponseException(status, ProblemDetail.forStatusAndDetail(status, detail), null);
    }
}
