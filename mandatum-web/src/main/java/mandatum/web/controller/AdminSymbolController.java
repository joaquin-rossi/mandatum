package mandatum.web.controller;

import java.util.List;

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
import mandatum.web.client.MandatumClient.Participant;
import mandatum.web.client.MarketData;
import mandatum.web.view.Pager;

import lombok.RequiredArgsConstructor;

// A symbol as an admin sees it
@Controller
@RequestMapping("/admin/symbols/{symbol}")
@RequiredArgsConstructor
public class AdminSymbolController {
    private static final int PARTICIPANTS_PAGE = 20;

    private final MandatumClient client;
    private final MarketData market;

    @GetMapping
    String symbol(@AuthenticationPrincipal WebUser user, @PathVariable String symbol, @RequestParam(defaultValue = "1") int page, Model model) {
        var book = market.book(symbol).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        List<Participant> participants = List.of();
        var unavailable = market.unavailable();
        try {
            participants = client.participants(user.getToken(), symbol);
        } catch (MandatumClient.RequestFailedException e) {
            unavailable = e.getMessage();
        }
        var path = "/admin/symbols/" + symbol;
        var shown = Pager.of(participants, page, PARTICIPANTS_PAGE, p -> Pager.url(path, Pager.param("page", p)));
        model.addAttribute("book", book);
        model.addAttribute("orders", participants.stream().mapToLong(Participant::orders).sum());
        model.addAttribute("openBuy", participants.stream().mapToLong(Participant::openBuy).sum());
        model.addAttribute("openSell", participants.stream().mapToLong(Participant::openSell).sum());
        model.addAttribute("count", (long) participants.size());
        model.addAttribute("participants", shown.items());
        model.addAttribute("pager", shown.pager());
        model.addAttribute("url", Pager.url(path, Pager.param("page", shown.pager().page())));
        model.addAttribute("unavailable", unavailable);
        return "admin-symbol";
    }

    @PostMapping("/orders/cancel")
    String clear(@AuthenticationPrincipal WebUser user, @PathVariable String symbol, RedirectAttributes redirect) {
        try {
            redirect.addFlashAttribute("message", TradingController.canceled(client.clear(user.getToken(), symbol)));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/admin/symbols/" + symbol;
    }
}
