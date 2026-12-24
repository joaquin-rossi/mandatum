package mandatum.server.controller;

import java.util.List;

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

import mandatum.ExchangeAdmin;
import mandatum.server.Users;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminController {
    // What is null does not change
    public record ChangeRequest(Integer decimals, Boolean paused) {}
    public record UserRequest(String name, String password, List<Users.Role> roles) {}

    private final ExchangeAdmin admin;
    private final Users users;

    @PostMapping("/symbols/{symbol}")
    @ResponseStatus(HttpStatus.CREATED)
    public void createSymbol(@PathVariable String symbol, @RequestParam(defaultValue = "0") int decimals) {
        admin.createSymbol(symbol, decimals);
    }

    @PatchMapping("/symbols/{symbol}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeSymbol(@PathVariable String symbol, @RequestBody ChangeRequest request) {
        if (request.decimals() != null) admin.setDecimals(symbol, request.decimals());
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
}
