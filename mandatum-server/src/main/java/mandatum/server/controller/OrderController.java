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

import mandatum.Exchange;
import mandatum.ExchangeHistory;
import mandatum.OrderDetails;
import mandatum.RejectReason;

import lombok.RequiredArgsConstructor;

// The trader's operations as single requests, for clients that do not keep a websocket open.
// Each answers once the operation is recorded.
@RestController
@RequestMapping("/orders")
@RequiredArgsConstructor
public class OrderController {
    // filled: how much of it traded already
    // selfTrades: the user's older orders that were canceled because this one would have traded with them
    public record SubmitResponse(long orderId, long filled, List<Long> selfTrades) {}
    public record CancelAllResponse(List<Long> orderIds) {}
    public record ReduceRequest(long qty) {}

    private final Exchange exchange;
    private final ExchangeHistory history;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SubmitResponse submit(@RequestBody OrderRequest request, Principal principal) {
        try (var trader = exchange.connectTrader(principal.getName())) {
            var result = trader.submit(request.symbol(), request.order());
            if (result.rejection() != null) {
                throw problem(HttpStatus.UNPROCESSABLE_CONTENT, "Order #" + result.orderId() + " rejected: " + describe(result.rejection()));
            }
            return new SubmitResponse(result.orderId(), result.filled(), result.selfTrades());
        }
    }

    private static String describe(RejectReason reason) {
        return switch (reason) {
            case MIN_FILL -> "less than the minimum can trade now";
            case WOULD_TAKE -> "it would trade now";
            case EXPIRED -> "it has already expired";
            default -> reason.name().toLowerCase(Locale.ROOT).replace('_', ' ');
        };
    }

    // Those in a symbol, or all of them
    @DeleteMapping
    public CancelAllResponse cancelAll(@RequestParam(required = false) String symbol, Principal principal) {
        try (var trader = exchange.connectTrader(principal.getName())) {
            return new CancelAllResponse(symbol == null ? trader.cancelAll() : trader.cancelAll(symbol));
        }
    }

    @DeleteMapping("/{orderId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable long orderId, Principal principal) {
        var symbol = find(orderId, principal).symbol();
        try (var trader = exchange.connectTrader(principal.getName())) {
            if (!trader.cancel(symbol, orderId)) throw notOpen();
        }
    }

    // qty: what the order is left with
    @PatchMapping("/{orderId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reduce(@PathVariable long orderId, @RequestBody ReduceRequest request, Principal principal) {
        var symbol = find(orderId, principal).symbol();
        try (var trader = exchange.connectTrader(principal.getName())) {
            if (trader.reduce(symbol, orderId, request.qty())) return;
        }
        var order = find(orderId, principal);
        if (order.status() != OrderDetails.Status.OPEN) throw notOpen();
        throw problem(HttpStatus.UNPROCESSABLE_CONTENT, "The quantity must be greater than 0 and less than the remaining " + order.remaining());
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
