package mandatum.server.controller;

import java.io.IOException;
import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.servlet.http.HttpServletResponse;

import mandatum.Currency;
import mandatum.ExchangeAdmin;
import mandatum.ExchangeHistory;
import mandatum.server.AdminActions;
import mandatum.server.AdminActions.Type;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
@Tag(name = "Admin")
public class AdminController {
    // What is null does not change
    public record ChangeRequest(Integer decimals, Currency currency, Boolean paused) {}
    public record ExchangeRequest(Boolean paused) {}
    public record AnnouncementRequest(String text) {}

    private static final int MAX_ACTIONS = 100, MAX_ANNOUNCEMENT = 200;

    private final ExchangeAdmin admin;
    private final ExchangeHistory history;
    private final AdminActions actions;

    @PatchMapping("/exchange")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Pause or resume the whole exchange", description = "While it is paused no symbol takes new orders. Each one keeps its own pause")
    public void changeExchange(@RequestBody ExchangeRequest request, Principal principal) {
        boolean paused = Objects.requireNonNull(request.paused(), "paused");
        admin.setPaused(paused);
        actions.add(principal.getName(), paused ? Type.EXCHANGE_PAUSED : Type.EXCHANGE_RESUMED, null, null);
    }

    @PutMapping("/announcement")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Tell something to everybody", description = "It is in the ExchangeStatus event until it is replaced or removed. Up to 200 characters")
    public void announce(@RequestBody AnnouncementRequest request, Principal principal) {
        var text = Objects.requireNonNull(request.text(), "text").strip();
        if (text.isEmpty() || text.length() > MAX_ANNOUNCEMENT) throw new IllegalArgumentException("The announcement must have 1 to " + MAX_ANNOUNCEMENT + " characters");
        admin.setAnnouncement(text);
        actions.add(principal.getName(), Type.ANNOUNCED, null, text);
    }

    @DeleteMapping("/announcement")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeAnnouncement(Principal principal) {
        admin.setAnnouncement(null);
        actions.add(principal.getName(), Type.ANNOUNCEMENT_REMOVED, null, null);
    }

    @DeleteMapping("/symbols/{symbol}/orders")
    @Operation(summary = "Cancel the open orders of every user in a symbol", description = "Each one is told that it was the exchange")
    public OrderController.CancelAllResponse clear(@PathVariable String symbol, Principal principal) {
        var canceled = admin.clear(symbol);
        if (!canceled.isEmpty()) actions.add(principal.getName(), Type.SYMBOL_CLEARED, symbol, UserController.orders(canceled.size()) + " canceled");
        return new OrderController.CancelAllResponse(canceled);
    }

    @PostMapping("/symbols/{symbol}")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a symbol", description = "currency and sign are what its prices are in, e.g. EUR and €. Both or none, which means USD and $")
    public void createSymbol(@PathVariable String symbol, @RequestParam(defaultValue = "0") int decimals,
                             @RequestParam(required = false) String currency, @RequestParam(required = false) String sign, Principal principal) {
        var in = currency == null && sign == null ? Currency.USD : new Currency(currency, sign);
        admin.createSymbol(symbol, decimals, in);
        actions.add(principal.getName(), Type.SYMBOL_CREATED, symbol, describe(decimals) + ", " + describe(in));
    }

    @PatchMapping("/symbols/{symbol}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeSymbol(@PathVariable String symbol, @RequestBody ChangeRequest request, Principal principal) {
        if (request.decimals() != null) {
            admin.setDecimals(symbol, request.decimals());
            actions.add(principal.getName(), Type.SYMBOL_CHANGED, symbol, describe(request.decimals()));
        }
        if (request.currency() != null) {
            admin.setCurrency(symbol, request.currency());
            actions.add(principal.getName(), Type.SYMBOL_CHANGED, symbol, describe(request.currency()));
        }
        if (request.paused() != null) {
            admin.setPaused(symbol, request.paused());
            actions.add(principal.getName(), request.paused() ? Type.SYMBOL_PAUSED : Type.SYMBOL_RESUMED, symbol, null);
        }
    }

    private static String describe(int decimals) {
        return decimals + (decimals == 1 ? " decimal" : " decimals");
    }

    private static String describe(Currency currency) {
        return currency.code() + " (" + currency.sign() + ")";
    }

    @GetMapping("/actions")
    @Operation(summary = "What the admins did", description = "Newest first, those before the one with the given id")
    public List<AdminActions.Action> actions(@RequestParam(defaultValue = "" + Long.MAX_VALUE) long before, @RequestParam(defaultValue = "20") int limit) {
        return actions.before(before, Math.clamp(limit, 1, MAX_ACTIONS));
    }

    @GetMapping(path = "/trades", produces = "text/csv")
    @Operation(summary = "The trades of a day (UTC) with both participants, for the settlement", description = """
        As CSV. The prices are in the smallest unit of the symbol. If the day is not over, those made so far.
        410 if the day was deleted.""")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "text/csv", schema = @Schema(type = "string")))
    public void trades(@RequestParam LocalDate day, HttpServletResponse response) throws IOException {
        var csv = Csv.start(response, "trades-" + day + ".csv", "trade_id", "time", "symbol", "qty", "price", "taker_side", "buyer", "buy_order_id", "seller", "sell_order_id");
        history.trades(day, t -> csv.row(t.tradeId(), t.time(), t.symbol(), t.fill().qty(), t.fill().price(), t.takerSide(), t.buyer(), t.buyOrderId(), t.seller(), t.sellOrderId()));
    }
}
