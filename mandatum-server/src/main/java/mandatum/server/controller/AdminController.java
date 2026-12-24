package mandatum.server.controller;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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
import mandatum.server.Users;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
@Tag(name = "Admin")
public class AdminController {
    // What is null does not change
    public record ChangeRequest(Integer decimals, Currency currency, Boolean paused) {}
    public record UserRequest(String name, String password, List<Users.Role> roles) {}

    private final ExchangeAdmin admin;
    private final Users users;
    private final ExchangeHistory history;

    @PostMapping("/symbols/{symbol}")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a symbol", description = "currency and sign are what its prices are in, e.g. EUR and €. Both or none, which means USD and $")
    public void createSymbol(@PathVariable String symbol, @RequestParam(defaultValue = "0") int decimals,
                             @RequestParam(required = false) String currency, @RequestParam(required = false) String sign) {
        admin.createSymbol(symbol, decimals, currency == null && sign == null ? Currency.USD : new Currency(currency, sign));
    }

    @PatchMapping("/symbols/{symbol}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeSymbol(@PathVariable String symbol, @RequestBody ChangeRequest request) {
        if (request.decimals() != null) admin.setDecimals(symbol, request.decimals());
        if (request.currency() != null) admin.setCurrency(symbol, request.currency());
        if (request.paused() != null) admin.setPaused(symbol, request.paused());
    }

    @GetMapping("/users")
    public List<Users.Account> users() {
        return users.all();
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    public void createUser(@RequestBody UserRequest request) {
        if (users.add(request.name(), request.password(), request.roles())) return;
        throw new ErrorResponseException(HttpStatus.CONFLICT, ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "User already exists: " + request.name()), null);
    }

    @GetMapping(path = "/trades", produces = "text/csv")
    @Operation(summary = "The trades of a day (UTC) with both participants, for the settlement", description = """
        As CSV. The prices are in the smallest unit of the symbol. If the day is not over, those made so far.
        410 if the day was deleted.""")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "text/csv", schema = @Schema(type = "string")))
    public void trades(@RequestParam LocalDate day, HttpServletResponse response) throws IOException {
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=trades-" + day + ".csv");
        var out = response.getWriter();
        out.print("trade_id,time,symbol,qty,price,taker_side,buyer,buy_order_id,seller,sell_order_id\n");
        history.trades(day, t -> out.print(Stream.of(t.tradeId(), t.time(), t.symbol(), t.fill().qty(), t.fill().price(), t.takerSide(),
            t.buyer(), t.buyOrderId(), t.seller(), t.sellOrderId()).map(AdminController::csv).collect(Collectors.joining(",", "", "\n"))));
    }

    private static String csv(Object value) {
        var text = value.toString();
        return text.matches("[^,\"\r\n]*") ? text : '"' + text.replace("\"", "\"\"") + '"';
    }
}
