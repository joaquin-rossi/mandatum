package mandatum.web.controller;

import java.util.function.Supplier;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import mandatum.web.WebUser;
import mandatum.web.client.MandatumClient;

import lombok.RequiredArgsConstructor;

// A user as an admin sees it
@Controller
@RequestMapping("/admin/users/{name}")
@RequiredArgsConstructor
public class UserController {
    private final MandatumClient client;
    private final TraderLists lists;

    @GetMapping
    String user(@AuthenticationPrincipal WebUser user, @PathVariable String name, TraderLists.At at, Model model) {
        var account = client.account(user.getToken(), name).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("account", account);
        lists.add(model, "/admin/users/" + account.name(), MandatumClient.Trader.of(user.getToken(), name), at);
        return "user";
    }

    @PostMapping("/password")
    String setPassword(@AuthenticationPrincipal WebUser user, @PathVariable String name, @RequestParam String password, RedirectAttributes redirect) {
        return done("/admin/users/" + name, redirect, () -> {
            client.setPassword(user.getToken(), name, password);
            return "Password of " + name + " changed";
        });
    }

    @PostMapping("/disabled")
    String setDisabled(@AuthenticationPrincipal WebUser user, @PathVariable String name, @RequestParam boolean disabled, RedirectAttributes redirect) {
        return done("/admin/users/" + name, redirect, () -> {
            client.setDisabled(user.getToken(), name, disabled);
            return "User " + name + (disabled ? " disabled" : " enabled");
        });
    }

    @PostMapping("/orders/{orderId}/cancel")
    String cancel(@AuthenticationPrincipal WebUser user, @PathVariable String name, @PathVariable long orderId, @RequestParam String back, RedirectAttributes redirect) {
        return done(back, redirect, () -> {
            client.cancel(MandatumClient.Trader.of(user.getToken(), name), orderId);
            return "Order #" + orderId + " canceled";
        });
    }

    // symbol: only the orders in it
    @PostMapping("/orders/cancel")
    String cancelAll(@AuthenticationPrincipal WebUser user, @PathVariable String name, @RequestParam(required = false) String symbol, @RequestParam String back,
                     RedirectAttributes redirect) {
        return done(back, redirect, () ->
            TradingController.canceled(client.cancelAll(MandatumClient.Trader.of(user.getToken(), name), symbol == null || symbol.isEmpty() ? null : symbol)));
    }

    // action: returns what to say
    private static String done(String back, RedirectAttributes redirect, Supplier<String> action) {
        try {
            redirect.addFlashAttribute("message", action.get());
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:" + TradingController.safe(back);
    }
}
