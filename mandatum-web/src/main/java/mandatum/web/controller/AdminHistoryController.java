package mandatum.web.controller;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import mandatum.web.WebUser;
import mandatum.web.client.MandatumClient;

import lombok.RequiredArgsConstructor;

// The orders and trades of any user
@Controller
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminHistoryController {
    private final MandatumClient client;

    // kind: order or trade
    @GetMapping("/find")
    String find(@AuthenticationPrincipal WebUser user, @RequestParam String kind, @RequestParam long id, RedirectAttributes redirect) {
        boolean trade = kind.equals("trade");
        try {
            var found = trade ? client.anyTrade(user.getToken(), id) : client.anyOrder(user.getToken(), id);
            if (found.isPresent()) return "redirect:/admin/" + (trade ? "trades/" : "orders/") + id;
            redirect.addFlashAttribute("error", "There is no " + (trade ? "trade" : "order") + " #" + id);
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/admin";
    }

    @GetMapping("/orders/{orderId}")
    String order(@AuthenticationPrincipal WebUser user, @PathVariable long orderId, @RequestParam(defaultValue = "1") int page, Model model) {
        var found = client.anyOrder(user.getToken(), orderId).orElseThrow(AdminHistoryController::notFound);
        model.addAttribute("participant", found.participant());
        return HistoryController.order(model, "/admin/orders/" + orderId, found.order(), page);
    }

    @GetMapping("/trades/{tradeId}")
    String trade(@AuthenticationPrincipal WebUser user, @PathVariable long tradeId, Model model) {
        var report = client.anyTrade(user.getToken(), tradeId).orElseThrow(AdminHistoryController::notFound);
        model.addAttribute("report", report);
        model.addAttribute("trade", report.trade());
        return "trade";
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
