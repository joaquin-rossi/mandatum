package mandatum.web.controller;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
import mandatum.web.view.Pager;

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

    private static final int ORDERS_PAGE = 20, ACTIVITY_PAGE = 20;

    private final MarketData market;
    private final MandatumClient client;

    // Also shown when the exchange is down, to say so.
    // activity: where each page after the first one starts, up to the current one. So a page is always the same,
    // whatever happens afterwards, and it is known which one is before it.
    @GetMapping
    String trading(@AuthenticationPrincipal WebUser user, @RequestParam(required = false) String symbol,
                   @RequestParam(defaultValue = "1") int orders, @RequestParam(defaultValue = "") List<Long> activity, Model model) {
        List<OpenOrder> openOrders = List.of();
        var events = new MandatumClient.Activity(List.of(), null);
        String unavailable = null;
        try {
            openOrders = client.openOrders(user.getToken()).stream().sorted(Comparator.comparingLong(OpenOrder::orderId).reversed()).toList();
            events = client.activity(user.getToken(), activity.isEmpty() ? null : activity.getLast(), ACTIVITY_PAGE);
        } catch (MandatumClient.RequestFailedException e) {
            unavailable = e.getMessage();
        }
        var page = Pager.of(openOrders, orders, ORDERS_PAGE, p -> url(p, activity));
        int shown = page.pager().page();
        model.addAttribute("openCount", (long) openOrders.size());
        model.addAttribute("openOrders", page.items());
        model.addAttribute("ordersPager", page.pager());
        // Where a cancel goes back to
        model.addAttribute("ordersUrl", url(shown, List.of()));
        model.addAttribute("activity", events.lines());
        model.addAttribute("activityPager", new Pager(activity.size() + 1, null,
            activity.isEmpty() ? null : url(shown, activity.subList(0, activity.size() - 1)),
            events.next() == null ? null : url(shown, Stream.concat(activity.stream(), Stream.of(events.next())).toList())));
        model.addAttribute("activityFirst", !activity.isEmpty());
        model.addAttribute("summaries", market.summaries());
        if (symbol != null && !model.containsAttribute("order")) model.addAttribute("order", new OrderInput(symbol, null, null, null));
        model.addAttribute("unavailable", unavailable);
        return "trading";
    }

    private static String url(int orders, List<Long> activity) {
        var params = new ArrayList<String>();
        if (orders > 1) params.add("orders=" + orders);
        if (!activity.isEmpty()) params.add("activity=" + activity.stream().map(String::valueOf).collect(Collectors.joining(",")));
        return "/trading" + (params.isEmpty() ? "" : "?" + String.join("&", params));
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
        return back.matches("/[A-Za-z0-9/_.?=-]*") && !back.startsWith("//") ? back : "/trading";
    }
}
