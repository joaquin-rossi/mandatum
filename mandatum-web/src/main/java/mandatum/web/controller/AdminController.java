package mandatum.web.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import mandatum.web.WebUser;
import mandatum.web.client.MandatumClient;

import lombok.RequiredArgsConstructor;

@Controller
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminController {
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
}
