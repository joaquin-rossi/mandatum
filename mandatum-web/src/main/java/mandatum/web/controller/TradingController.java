package mandatum.web.controller;

import java.io.Serializable;
import java.util.Comparator;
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
import mandatum.web.client.OpenOrder;
import mandatum.web.view.Format;

import lombok.RequiredArgsConstructor;

@Controller
@RequestMapping("/trading")
@RequiredArgsConstructor
public class TradingController {
    // A message about an order, shown as before + link to the order + after
    public record OrderNotice(boolean error, String before, long orderId, String after, List<Long> selfTrades) implements Serializable {
        OrderNotice(boolean error, String before, long orderId, String after) {
            this(error, before, orderId, after, List.of());
        }
    }

    // What the order form is filled with after submitting
    public record OrderInput(String symbol, String side, Long price, Long qty) implements Serializable {}

    private static final String DEFAULT_ACTIVITY = "20";
    private static final int MAX_ACTIVITY = 500;

    private final MarketData market;
    private final MandatumClient client;

    // Also shown when the exchange is down, to say so
    @GetMapping
    String trading(@AuthenticationPrincipal WebUser user, @RequestParam(required = false) String symbol,
                   @RequestParam(defaultValue = DEFAULT_ACTIVITY) int activityLimit,
                   @RequestParam(defaultValue = "100") long ordersLimit, Model model) {
        int limit = Math.clamp(activityLimit, 1, MAX_ACTIVITY);
        List<OpenOrder> openOrders = List.of();
        var activity = new MandatumClient.Activity(List.of(), false);
        String unavailable = null;
        try {
            openOrders = client.openOrders(user.getToken()).stream().sorted(Comparator.comparingLong(OpenOrder::orderId).reversed()).toList();
            activity = client.activity(user.getToken(), Math.min(limit * 5, MAX_ACTIVITY));
        } catch (MandatumClient.RequestFailedException e) {
            unavailable = e.getMessage();
        }
        model.addAttribute("openCount", (long) openOrders.size());
        model.addAttribute("openOrders", openOrders.stream().limit(Math.max(ordersLimit, 1)).toList());
        model.addAttribute("ordersLimit", ordersLimit);
        model.addAttribute("moreOrders", openOrders.size() > ordersLimit ? Math.max(ordersLimit, 1) * 5L : null);
        model.addAttribute("activityLimit", limit);
        // Several events may be one line, so more are asked for than lines shown
        model.addAttribute("activity", activity.lines().stream().limit(limit).toList());
        model.addAttribute("moreActivity", (activity.more() || activity.lines().size() > limit) && limit < MAX_ACTIVITY ? Math.min(limit * 5, MAX_ACTIVITY) : null);
        model.addAttribute("unavailable", unavailable);
        model.addAttribute("activityFirst", limit > Integer.parseInt(DEFAULT_ACTIVITY));
        model.addAttribute("summaries", market.summaries());
        if (symbol != null && !model.containsAttribute("order")) model.addAttribute("order", new OrderInput(symbol, null, null, null));
        return "trading";
    }

    @PostMapping("/orders")
    String submit(@AuthenticationPrincipal WebUser user,
                  @RequestParam String symbol, @RequestParam String side,
                  @RequestParam long price, @RequestParam long qty, RedirectAttributes redirect) {
        // Keep the symbol and side for the next order; after an error, everything
        try {
            var result = client.submit(user.getToken(), symbol, side, price, qty);
            redirect.addFlashAttribute("notice", new OrderNotice(false, "", result.orderId(),
                " submitted: " + Format.side(side) + " " + Format.number(qty) + " " + symbol + " @ " + Format.number(price), result.selfTrades()));
            redirect.addFlashAttribute("order", new OrderInput(symbol, side, null, null));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
            redirect.addFlashAttribute("order", new OrderInput(symbol, side, price, qty));
        }
        return "redirect:/trading";
    }

    @PostMapping("/orders/{orderId}/cancel")
    String cancel(@AuthenticationPrincipal WebUser user, @PathVariable long orderId,
                  @RequestParam(defaultValue = "/trading") String back, RedirectAttributes redirect) {
        try {
            client.cancel(user.getToken(), orderId);
            redirect.addFlashAttribute("notice", new OrderNotice(false, "", orderId, " canceled"));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("notice", new OrderNotice(true, "", orderId, " not canceled. " + e.getMessage()));
        }
        return "redirect:" + safe(back);
    }

    @PostMapping("/orders/{orderId}/reduce")
    String reduce(@AuthenticationPrincipal WebUser user, @PathVariable long orderId, @RequestParam long qty,
                  @RequestParam(defaultValue = "/trading") String back, RedirectAttributes redirect) {
        try {
            client.reduce(user.getToken(), orderId, qty);
            redirect.addFlashAttribute("notice", new OrderNotice(false, "", orderId, " reduced to " + Format.number(qty)));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("notice", new OrderNotice(true, "", orderId, " not reduced. " + e.getMessage()));
        }
        return "redirect:" + safe(back);
    }

    // Only local paths, to avoid open redirects
    private static String safe(String back) {
        return back.matches("/[A-Za-z0-9/_.-]*") && !back.startsWith("//") ? back : "/trading";
    }
}
