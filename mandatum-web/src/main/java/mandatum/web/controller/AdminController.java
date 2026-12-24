package mandatum.web.controller;

import java.util.ArrayList;
import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import mandatum.web.WebUser;
import mandatum.web.client.MandatumClient;
import mandatum.web.client.MarketData;
import mandatum.web.view.Pager;

import lombok.RequiredArgsConstructor;

@Controller
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminController {
    private static final int SYMBOLS_PAGE = 20, USERS_PAGE = 20;

    private final MandatumClient server;
    private final MarketData market;

    // Also shown when the exchange is down, to say so
    @GetMapping
    String admin(@AuthenticationPrincipal WebUser user, @RequestParam(defaultValue = "1") int symbols, @RequestParam(defaultValue = "1") int users, Model model) {
        List<MandatumClient.Account> accounts = List.of();
        var unavailable = market.unavailable();
        try {
            accounts = server.accounts(user.getToken());
        } catch (MandatumClient.RequestFailedException e) {
            unavailable = e.getMessage();
        }
        var symbolsPage = Pager.of(List.copyOf(market.books()), symbols, SYMBOLS_PAGE, p -> url(p, users));
        int shown = symbolsPage.pager().page();
        var usersPage = Pager.of(accounts, users, USERS_PAGE, p -> url(shown, p));
        model.addAttribute("symbols", symbolsPage.items());
        model.addAttribute("symbolsPager", symbolsPage.pager());
        model.addAttribute("users", usersPage.items());
        model.addAttribute("usersPager", usersPage.pager());
        model.addAttribute("url", url(shown, usersPage.pager().page()));
        model.addAttribute("unavailable", unavailable);
        return "admin";
    }

    private static String url(int symbols, int users) {
        var params = new ArrayList<String>();
        if (symbols > 1) params.add("symbols=" + symbols);
        if (users > 1) params.add("users=" + users);
        return "/admin" + (params.isEmpty() ? "" : "?" + String.join("&", params));
    }

    @PostMapping("/symbols")
    String createSymbol(@AuthenticationPrincipal WebUser user, @RequestParam String symbol,
                        @RequestParam(defaultValue = "0") int decimals, @RequestParam String currency, @RequestParam String sign,
                        RedirectAttributes redirect) {
        var name = symbol.strip().toUpperCase();
        try {
            if (!name.matches("[A-Z0-9._-]{1,16}")) {
                throw new MandatumClient.RequestFailedException("Invalid symbol: use 1 to 16 letters, digits, '.', '_' or '-'");
            }
            server.createSymbol(user.getToken(), name, decimals, currency.strip().toUpperCase(), sign.strip());
            redirect.addFlashAttribute("message", "Symbol " + name + " created");
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("symbolError", e.getMessage());
            redirect.addFlashAttribute("symbolName", symbol);
            redirect.addFlashAttribute("decimals", decimals);
            redirect.addFlashAttribute("currency", currency);
            redirect.addFlashAttribute("sign", sign);
        }
        return "redirect:/admin";
    }

    @PostMapping("/symbols/{symbol}/paused")
    String setPaused(@AuthenticationPrincipal WebUser user, @PathVariable String symbol, @RequestParam boolean paused,
                     @RequestParam(defaultValue = "/admin") String back, RedirectAttributes redirect) {
        try {
            server.setPaused(user.getToken(), symbol, paused);
            redirect.addFlashAttribute("message", symbol + (paused ? " paused" : " resumed"));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:" + TradingController.safe(back);
    }

    @PostMapping("/users")
    String createUser(@AuthenticationPrincipal WebUser user, @RequestParam String name, @RequestParam String password,
                      @RequestParam String role, RedirectAttributes redirect) {
        try {
            server.createAccount(user.getToken(), name.strip(), password, role);
            redirect.addFlashAttribute("message", "User " + name.strip() + " created");
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("userError", e.getMessage());
            redirect.addFlashAttribute("userName", name);
            redirect.addFlashAttribute("role", role);
        }
        return "redirect:/admin";
    }
}
