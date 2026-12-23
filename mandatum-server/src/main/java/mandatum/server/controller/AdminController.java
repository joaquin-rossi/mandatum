package mandatum.server.controller;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import mandatum.ExchangeAdmin;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminController {
    public record ChangeRequest(int decimals) {}

    private final ExchangeAdmin admin;

    @PostMapping("/symbols/{symbol}")
    @ResponseStatus(HttpStatus.CREATED)
    public void createSymbol(@PathVariable String symbol, @RequestParam(defaultValue = "0") int decimals) {
        admin.createSymbol(symbol, decimals);
    }

    @PatchMapping("/symbols/{symbol}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeSymbol(@PathVariable String symbol, @RequestBody ChangeRequest request) {
        admin.setDecimals(symbol, request.decimals());
    }
}
