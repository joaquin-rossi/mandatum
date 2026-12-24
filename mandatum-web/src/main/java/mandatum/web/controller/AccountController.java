package mandatum.web.controller;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneOffset;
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

import jakarta.servlet.http.HttpServletResponse;

import mandatum.web.WebProperties;
import mandatum.web.WebUser;
import mandatum.web.client.MandatumClient;
import mandatum.web.client.MarketData;
import mandatum.web.view.Pager;

import lombok.RequiredArgsConstructor;

@Controller
@RequestMapping("/account")
@RequiredArgsConstructor
public class AccountController {
    private static final int TOKENS_PAGE = 20;

    private final MandatumClient client;
    private final MarketData market;
    private final WebProperties properties;

    @GetMapping
    String account(@AuthenticationPrincipal WebUser user, @RequestParam(defaultValue = "1") int tokens, Model model) {
        List<MandatumClient.ApiToken> all = List.of();
        var unavailable = market.unavailable();
        try {
            all = client.apiTokens(user.getToken());
        } catch (MandatumClient.RequestFailedException e) {
            unavailable = e.getMessage();
        }
        var page = Pager.of(all, tokens, TOKENS_PAGE, p -> Pager.url("/account", Pager.param("tokens", p)));
        model.addAttribute("tokens", page.items());
        model.addAttribute("tokensPager", page.pager());
        model.addAttribute("today", LocalDate.now(ZoneOffset.UTC));
        model.addAttribute("docs", properties.publicUrl().resolve("/swagger-ui.html"));
        model.addAttribute("unavailable", unavailable);
        return "account";
    }

    // Null once the file is sent
    @GetMapping("/trades")
    String trades(@AuthenticationPrincipal WebUser user, @RequestParam LocalDate day, HttpServletResponse response, RedirectAttributes redirect) throws IOException {
        try (var trades = client.ownTrades(user.getToken(), day)) {
            return AdminController.send(trades, day, response);
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
            return "redirect:/account";
        }
    }

    @PostMapping("/password")
    String changePassword(@AuthenticationPrincipal WebUser user, @RequestParam String current, @RequestParam String password, RedirectAttributes redirect) {
        try {
            client.changePassword(user.getToken(), current, password);
            redirect.addFlashAttribute("message", "Password changed");
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("passwordError", e.getMessage());
        }
        return "redirect:/account";
    }

    @PostMapping("/tokens")
    String createToken(@AuthenticationPrincipal WebUser user, @RequestParam String name, @RequestParam int days, RedirectAttributes redirect) {
        try {
            var created = client.createApiToken(user.getToken(), name, days);
            redirect.addFlashAttribute("newToken", created.token());
            redirect.addFlashAttribute("newTokenName", created.name());
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("tokenError", e.getMessage());
            redirect.addFlashAttribute("tokenName", name);
            redirect.addFlashAttribute("days", days);
        }
        return "redirect:/account";
    }

    @PostMapping("/tokens/{id}/revoke")
    String revokeToken(@AuthenticationPrincipal WebUser user, @PathVariable String id, RedirectAttributes redirect) {
        try {
            client.revokeApiToken(user.getToken(), id);
            redirect.addFlashAttribute("message", "Token revoked");
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/account";
    }
}
