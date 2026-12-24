package mandatum.web.controller;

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
import mandatum.web.view.Pager;

import lombok.RequiredArgsConstructor;

@Controller
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminController {
    private static final int USERS_PAGE = 20;

    private final MandatumClient server;

    @PostMapping("/symbols")
    String createSymbol(@AuthenticationPrincipal WebUser user, @RequestParam String symbol,
                        @RequestParam(defaultValue = "0") int decimals, RedirectAttributes redirect) {
        var name = symbol.strip().toUpperCase();
        if (!name.matches("[A-Z0-9._-]{1,16}")) {
            redirect.addFlashAttribute("error", "Invalid symbol: use 1 to 16 letters, digits, '.', '_' or '-'");
            return "redirect:/";
        }
        try {
            server.createSymbol(user.getToken(), name, decimals);
            redirect.addFlashAttribute("message", "Symbol " + name + " created");
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/";
    }

    @PostMapping("/symbols/{symbol}/paused")
    String setPaused(@AuthenticationPrincipal WebUser user, @PathVariable String symbol, @RequestParam boolean paused, RedirectAttributes redirect) {
        try {
            server.setPaused(user.getToken(), symbol, paused);
            redirect.addFlashAttribute("message", symbol + (paused ? " paused" : " resumed"));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/market/" + symbol;
    }

    @GetMapping("/users")
    String users(@AuthenticationPrincipal WebUser user, @RequestParam(defaultValue = "1") int page, Model model) {
        var accounts = Pager.of(server.accounts(user.getToken()), page, USERS_PAGE, p -> "/admin/users?page=" + p);
        model.addAttribute("accounts", accounts.items());
        model.addAttribute("pager", accounts.pager());
        return "users";
    }

    @PostMapping("/users")
    String createUser(@AuthenticationPrincipal WebUser user, @RequestParam String name, @RequestParam String password,
                      @RequestParam String role, RedirectAttributes redirect) {
        try {
            server.createAccount(user.getToken(), name.strip(), password, role);
            redirect.addFlashAttribute("message", "User " + name.strip() + " created");
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
            redirect.addFlashAttribute("name", name);
        }
        return "redirect:/admin/users";
    }
}
