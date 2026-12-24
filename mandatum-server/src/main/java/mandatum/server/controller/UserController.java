package mandatum.server.controller;

import java.security.Principal;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.DeleteMapping;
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
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

import mandatum.ExchangeAdmin;
import mandatum.ExchangeHistory;
import mandatum.Position;
import mandatum.TraderEvent;
import mandatum.server.AdminActions;
import mandatum.server.AdminActions.Type;
import mandatum.server.Users;
import mandatum.server.token.TokenAuthentication;
import mandatum.server.token.Tokens;

import lombok.RequiredArgsConstructor;

// The users and what they have in the exchange, for the admins
@RestController
@RequestMapping("/admin/users")
@RequiredArgsConstructor
@Tag(name = "Users")
public class UserController {
    public record CreateRequest(String name, String password, List<Users.Role> roles) {}
    // What is null does not change
    public record ChangeRequest(
        @Schema(description = "Ends the sessions of the user. The API tokens stay")
        String password,
        @Schema(description = "A disabled user cannot sign in. Disabling one revokes every token and cancels every open order")
        Boolean disabled
    ) {}

    private final Users users;
    private final Tokens tokens;
    private final ExchangeAdmin admin;
    private final ExchangeHistory history;
    private final HistoryController histories;
    private final AdminActions actions;

    @GetMapping
    public List<Users.Account> all() {
        return users.all();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public void create(@RequestBody CreateRequest request, Principal principal) {
        if (!users.add(request.name(), request.password(), request.roles())) throw problem(HttpStatus.CONFLICT, "User already exists: " + request.name());
        actions.add(principal.getName(), Type.USER_CREATED, request.name(), String.join(", ", request.roles().stream().map(r -> r.name().toLowerCase()).toList()));
    }

    @GetMapping("/{name}")
    public Users.Account user(@PathVariable String name) {
        return users.find(name).orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "User does not exist: " + name));
    }

    @PatchMapping("/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Change the password of a user, or disable or enable one")
    public void change(@PathVariable String name, @RequestBody ChangeRequest request, Principal principal) {
        var user = user(name);
        if (request.disabled() != null && request.disabled() && name.equals(principal.getName())) throw problem(HttpStatus.CONFLICT, "You cannot disable yourself");
        if (request.password() != null) {
            users.setPassword(name, request.password());
            // Not the one that asks for it, which may be of the same user
            var current = principal instanceof TokenAuthentication t ? t.token().id() : null;
            tokens.of(name).stream().filter(t -> t.isSession() && !t.id().equals(current)).forEach(t -> tokens.revoke(t.id()));
            actions.add(principal.getName(), Type.PASSWORD_CHANGED, name, null);
        }
        if (request.disabled() != null && request.disabled() != user.disabled()) {
            users.setDisabled(name, request.disabled());
            if (!request.disabled()) {
                actions.add(principal.getName(), Type.USER_ENABLED, name, null);
                return;
            }
            tokens.of(name).forEach(t -> tokens.revoke(t.id()));
            int canceled = admin.cancelAll(name).size();
            actions.add(principal.getName(), Type.USER_DISABLED, name, canceled == 0 ? null : orders(canceled) + " canceled");
        }
    }

    @GetMapping("/{name}/orders")
    @Operation(summary = "The open orders of a user, as in /orders")
    public List<TraderEvent.Open> openOrders(@PathVariable String name) {
        return histories.openOrders(as(name));
    }

    @GetMapping("/{name}/positions")
    @Operation(summary = "As in /positions")
    public List<Position> positions(@PathVariable String name) {
        return histories.positions(as(name));
    }

    @GetMapping("/{name}/activity")
    @Operation(summary = "As in /activity")
    public List<HistoryController.ChangeResponse> activity(@PathVariable String name, @RequestParam(defaultValue = "50") int limit, @RequestParam(required = false) Long before,
                                                           @RequestParam(required = false) Long after, @RequestParam(required = false) String symbol) {
        return histories.activity(limit, before, after, symbol, as(name));
    }

    @DeleteMapping("/{name}/orders")
    @Operation(summary = "Cancel the open orders of a user in a symbol, or all of them", description = "The user is told that it was the exchange")
    public OrderController.CancelAllResponse cancelAll(@PathVariable String name, @RequestParam(required = false) String symbol, Principal principal) {
        user(name);
        var canceled = symbol == null ? admin.cancelAll(name) : admin.cancelAll(name, symbol);
        if (!canceled.isEmpty()) actions.add(principal.getName(), Type.ORDERS_CANCELED, name, orders(canceled.size()) + (symbol == null ? "" : " in " + symbol));
        return new OrderController.CancelAllResponse(canceled);
    }

    @DeleteMapping("/{name}/orders/{orderId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Cancel an order of a user", description = "The user is told that it was the exchange. 409 if it is not open any more")
    public void cancel(@PathVariable String name, @PathVariable long orderId, Principal principal) {
        user(name);
        var order = history.order(name, orderId).orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "Order does not exist: " + orderId));
        if (!admin.cancel(name, order.symbol(), orderId)) throw problem(HttpStatus.CONFLICT, "The order is no longer open");
        actions.add(principal.getName(), Type.ORDERS_CANCELED, name, "Order #" + orderId + " in " + order.symbol());
    }

    private Principal as(String name) {
        user(name);
        return () -> name;
    }

    private static String orders(int count) {
        return count + (count == 1 ? " order" : " orders");
    }

    private static ErrorResponseException problem(HttpStatus status, String detail) {
        return new ErrorResponseException(status, ProblemDetail.forStatusAndDetail(status, detail), null);
    }
}
