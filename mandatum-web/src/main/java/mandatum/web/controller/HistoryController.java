package mandatum.web.controller;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import mandatum.web.WebUser;
import mandatum.web.client.MandatumClient;
import mandatum.web.client.OrderInfo;
import mandatum.web.view.Pager;

import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class HistoryController {
    private static final int HISTORY_PAGE = 20;

    private final MandatumClient server;

    @GetMapping("/trading/orders/{orderId}")
    String order(@AuthenticationPrincipal WebUser user, @PathVariable long orderId, @RequestParam(defaultValue = "1") int page, Model model) {
        return order(model, "/trading/orders/" + orderId, server.order(user.getToken(), orderId).orElseThrow(HistoryController::notFound), page);
    }

    // url: of the page. With a participant in the model, it is an admin who looks at the order
    static String order(Model model, String url, OrderInfo details, int page) {
        model.addAttribute("self", url);
        // Not "order", which is what the order form is filled with
        model.addAttribute("details", details);
        model.addAttribute("history", Pager.of(details.events(), page, HISTORY_PAGE, p -> url + "?page=" + p));
        return "order";
    }

    @GetMapping("/market/{symbol}/trades/{tradeId}")
    String trade(@AuthenticationPrincipal WebUser user, @PathVariable String symbol, @PathVariable long tradeId, Model model) {
        var trade = server.trade(user.getToken(), tradeId).filter(t -> t.symbol().equals(symbol)).orElseThrow(HistoryController::notFound);
        model.addAttribute("trade", trade);
        return "trade";
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
