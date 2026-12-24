package mandatum.web.controller;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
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
import mandatum.web.view.LoadChart;
import mandatum.web.view.Pager;

import lombok.RequiredArgsConstructor;

@Controller
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminController {
    private static final int SYMBOLS_PAGE = 20, USERS_PAGE = 20, DAYS_PAGE = 10, ACTIONS_PAGE = 10;

    private final MandatumClient server;
    private final MarketData market;

    // The parameters of the page; actions: where each of its pages starts
    record At(Integer symbols, Integer users, Integer days, List<Long> actions) {
        At {
            if (symbols == null) symbols = 1;
            if (users == null) users = 1;
            if (days == null) days = 1;
            if (actions == null) actions = List.of();
        }

        String url() {
            return Pager.url("/admin", Pager.param("symbols", symbols), Pager.param("users", users), Pager.param("days", days), Pager.param("actions", actions));
        }
    }

    // Also shown when the exchange is down, to say so
    @GetMapping
    String admin(@AuthenticationPrincipal WebUser user, At at, Model model) {
        List<MandatumClient.Account> accounts = List.of();
        List<MandatumClient.AdminAction> actions = List.of();
        MandatumClient.Status status = null;
        List<MandatumClient.LoadInterval> load = List.of();
        var unavailable = market.unavailable();
        try {
            accounts = server.accounts(user.getToken());
            status = server.status(user.getToken());
            load = server.load(user.getToken());
            // One more, to know if there is another page
            actions = server.adminActions(user.getToken(), at.actions().isEmpty() ? null : at.actions().getLast(), ACTIONS_PAGE + 1);
        } catch (MandatumClient.RequestFailedException e) {
            unavailable = e.getMessage();
        }
        var symbolsPage = Pager.of(List.copyOf(market.books()), at.symbols(), SYMBOLS_PAGE, p -> new At(p, at.users(), at.days(), at.actions()).url());
        var usersPage = Pager.of(accounts, at.users(), USERS_PAGE, p -> new At(at.symbols(), p, at.days(), at.actions()).url());
        var daysPage = Pager.of(status == null ? List.<MandatumClient.Day>of() : status.days(), at.days(), DAYS_PAGE, p -> new At(at.symbols(), at.users(), p, at.actions()).url());
        var shown = actions.stream().limit(ACTIONS_PAGE).toList();
        model.addAttribute("symbols", symbolsPage.items());
        model.addAttribute("symbolsPager", symbolsPage.pager());
        model.addAttribute("users", usersPage.items());
        model.addAttribute("usersPager", usersPage.pager());
        model.addAttribute("status", status);
        model.addAttribute("rate", LoadChart.rate(load, Instant.now()));
        model.addAttribute("latency", LoadChart.latency(load, Instant.now()));
        model.addAttribute("days", daysPage.items());
        model.addAttribute("daysPager", daysPage.pager());
        model.addAttribute("actions", shown);
        model.addAttribute("actionsPager", Pager.of(at.actions(), actions.size() > ACTIONS_PAGE ? shown.getLast().id() : null,
            a -> new At(at.symbols(), at.users(), at.days(), a).url()));
        model.addAttribute("url", new At(at.symbols(), at.users(), at.days(), List.of()).url());
        model.addAttribute("unavailable", unavailable);
        return "admin";
    }

    @PostMapping("/exchange/paused")
    String setPaused(@AuthenticationPrincipal WebUser user, @RequestParam boolean paused, @RequestParam(defaultValue = "/admin") String back, RedirectAttributes redirect) {
        try {
            server.setPaused(user.getToken(), paused);
            redirect.addFlashAttribute("message", paused ? "Exchange paused" : "Exchange resumed");
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:" + TradingController.safe(back);
    }

    // text: empty to remove it
    @PostMapping("/announcement")
    String announce(@AuthenticationPrincipal WebUser user, @RequestParam(defaultValue = "") String text, RedirectAttributes redirect) {
        try {
            if (text.isBlank()) server.removeAnnouncement(user.getToken());
            else server.announce(user.getToken(), text);
            redirect.addFlashAttribute("message", text.isBlank() ? "Announcement removed" : "Announcement published");
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/admin";
    }

    // Null once the file is sent
    @GetMapping("/trades")
    String trades(@AuthenticationPrincipal WebUser user, @RequestParam LocalDate day, HttpServletResponse response, RedirectAttributes redirect) throws IOException {
        try (var trades = server.trades(user.getToken(), day)) {
            return send(trades, day, response);
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
            return "redirect:/admin";
        }
    }

    static String send(InputStream trades, LocalDate day, HttpServletResponse response) throws IOException {
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=trades-" + day + ".csv");
        trades.transferTo(response.getOutputStream());
        return null;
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
