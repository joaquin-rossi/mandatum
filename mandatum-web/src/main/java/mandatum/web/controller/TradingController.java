package mandatum.web.controller;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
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
import mandatum.web.client.NewOrder;
import mandatum.web.client.OpenOrder;
import mandatum.web.client.Position;
import mandatum.web.view.Format;
import mandatum.web.view.OrderEstimate;
import mandatum.web.view.Pager;
import mandatum.web.view.PositionRow;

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

    // What the order form is filled with when the order was not accepted. trigger: above, below or empty
    public record OrderInput(String side, Long qty, BigDecimal price, boolean canTake, boolean canMake, Long minFill, Instant expiresAt,
                             String trigger, BigDecimal triggerPrice) implements Serializable {
        static final OrderInput EMPTY = new OrderInput("BUY", null, null, true, true, null, null, "", null);

        NewOrder order(String symbol, int decimals) {
            return new NewOrder(symbol, side, qty == null ? 0 : qty, price == null ? null : units(price, decimals), canTake, canMake, minFill == null ? 0 : minFill, expiresAt,
                trigger(decimals));
        }

        private NewOrder.Trigger trigger(int decimals) {
            if (trigger == null || trigger.isEmpty()) return null;
            if (triggerPrice == null) throw new MandatumClient.RequestFailedException("The trigger needs a price");
            long units = units(triggerPrice, decimals);
            return trigger.equals("above") ? new NewOrder.Trigger(units, null) : new NewOrder.Trigger(null, units);
        }
    }

    private static final int POSITIONS_PAGE = 10, ORDERS_PAGE = 10, ACTIVITY_PAGE = 10;

    private final MandatumClient client;
    private final MarketData market;

    // Also shown when the exchange is down, to say so.
    // activity: where each page after the first one starts, up to the current one. So a page is always the same,
    // whatever happens afterwards, and it is known which one is before it.
    @GetMapping
    String trading(@AuthenticationPrincipal WebUser user, @RequestParam(defaultValue = "1") int positions,
                   @RequestParam(defaultValue = "1") int orders, @RequestParam(defaultValue = "") List<Long> activity, Model model) {
        List<Position> held = List.of();
        List<OpenOrder> openOrders = List.of();
        var events = new MandatumClient.Activity(List.of(), null);
        String unavailable = null;
        try {
            held = client.positions(user.getToken());
            openOrders = client.openOrders(user.getToken()).stream().sorted(Comparator.comparingLong(OpenOrder::orderId).reversed()).toList();
            events = client.activity(user.getToken(), activity.isEmpty() ? null : activity.getLast(), ACTIVITY_PAGE);
        } catch (MandatumClient.RequestFailedException e) {
            unavailable = e.getMessage();
        }
        var positionsPage = Pager.of(PositionRow.of(held, openOrders), positions, POSITIONS_PAGE, p -> url(p, orders, activity));
        int positionsShown = positionsPage.pager().page();
        var page = Pager.of(openOrders, orders, ORDERS_PAGE, p -> url(positionsShown, p, activity));
        int shown = page.pager().page();
        model.addAttribute("positions", positionsPage.items());
        model.addAttribute("positionsPager", positionsPage.pager());
        model.addAttribute("openCount", (long) openOrders.size());
        model.addAttribute("openOrders", page.items());
        model.addAttribute("ordersPager", page.pager());
        // Where a cancel goes back to
        model.addAttribute("ordersUrl", url(positionsShown, shown, List.of()));
        model.addAttribute("activity", events.lines());
        model.addAttribute("activityPager", new Pager(activity.size() + 1, null,
            activity.isEmpty() ? null : url(positionsShown, shown, activity.subList(0, activity.size() - 1)),
            events.next() == null ? null : url(positionsShown, shown, Stream.concat(activity.stream(), Stream.of(events.next())).toList())));
        model.addAttribute("activityFirst", !activity.isEmpty());
        model.addAttribute("unavailable", unavailable);
        return "trading";
    }

    private static String url(int positions, int orders, List<Long> activity) {
        var params = new ArrayList<String>();
        if (positions > 1) params.add("positions=" + positions);
        if (orders > 1) params.add("orders=" + orders);
        if (!activity.isEmpty()) params.add("activity=" + activity.stream().map(String::valueOf).collect(Collectors.joining(",")));
        return "/trading" + (params.isEmpty() ? "" : "?" + String.join("&", params));
    }

    @PostMapping("/orders")
    String submit(@AuthenticationPrincipal WebUser user,
                  @RequestParam String symbol, OrderInput input, @RequestParam(defaultValue = "/trading") String back, RedirectAttributes redirect) {
        try {
            var book = market.book(symbol).orElseThrow(() -> new MandatumClient.RequestFailedException("Unknown symbol: " + symbol));
            var order = input.order(symbol, book.decimals());
            var result = client.submit(user.getToken(), order);
            redirect.addFlashAttribute("notice", new OrderNotice(false, "", result.orderId(),
                " submitted: " + Format.side(order.side()) + " " + Format.number(order.qty()) + " " + symbol
                    + (order.price() == null ? " at any price" : " @ " + Format.price(order.price(), book.decimals()))
                    + (result.filled() > 0 || (!order.canMake() && order.trigger() == null) ? ". " + Format.number(result.filled()) + " traded" : ""), result.selfTrades()));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("orderError", e.getMessage());
            redirect.addFlashAttribute("order", input);
        }
        return "redirect:" + safe(back);
    }

    // Empty when the order would not be accepted
    @GetMapping("/estimate")
    String estimate(@AuthenticationPrincipal WebUser user, @RequestParam String symbol, OrderInput input, Model model) {
        var book = market.book(symbol);
        if (book.isPresent() && (input.price() != null || !input.canMake())) {
            try {
                var last = book.get().lastTrade() == null ? null : book.get().lastTrade().price();
                var own = client.openOrders(user.getToken()).stream().filter(o -> o.symbol().equals(symbol)).toList();
                model.addAttribute("estimate", OrderEstimate.of(book.get().depth(), last, own, input.order(symbol, book.get().decimals())));
                model.addAttribute("decimals", book.get().decimals());
            } catch (MandatumClient.RequestFailedException e) {
                // Sending the order tells why
            }
        }
        return "fragments/estimate";
    }

    private static long units(BigDecimal price, int decimals) {
        try {
            return price.movePointRight(decimals).longValueExact();
        } catch (ArithmeticException e) {
            throw new MandatumClient.RequestFailedException("The price must be a multiple of " + Format.price(1L, decimals));
        }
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

    // symbol: only the orders in it
    @PostMapping("/orders/cancel")
    String cancelAll(@AuthenticationPrincipal WebUser user, @RequestParam(required = false) String symbol,
                     @RequestParam(defaultValue = "/trading") String back, RedirectAttributes redirect) {
        try {
            int canceled = client.cancelAll(user.getToken(), symbol);
            redirect.addFlashAttribute("message", canceled == 1 ? "1 order canceled" : Format.number((long) canceled) + " orders canceled");
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", "Orders not canceled. " + e.getMessage());
        }
        return "redirect:" + safe(back);
    }

    // qty, price: missing for what does not change
    @PostMapping("/orders/{orderId}/change")
    String change(@AuthenticationPrincipal WebUser user, @PathVariable long orderId, @RequestParam String symbol,
                  @RequestParam(required = false) Long qty, @RequestParam(required = false) BigDecimal price, @RequestParam(defaultValue = "/trading") String back, RedirectAttributes redirect) {
        try {
            if (qty == null && price == null) throw new MandatumClient.RequestFailedException("Write the new quantity, the new price or both");
            int decimals = market.book(symbol).orElseThrow(() -> new MandatumClient.RequestFailedException("Unknown symbol: " + symbol)).decimals();
            var units = price == null ? null : units(price, decimals);
            var result = client.change(user.getToken(), orderId, qty, units);
            redirect.addFlashAttribute("notice", new OrderNotice(false, "", orderId, " changed to "
                + (qty == null ? "a price of " : Format.number(qty) + (units == null ? "" : " @ ")) + (units == null ? "" : Format.price(units, decimals))
                + (result.filled() > 0 ? ". " + Format.number(result.filled()) + " traded" : ""), result.selfTrades()));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("notice", new OrderNotice(true, "", orderId, " not changed. " + e.getMessage()));
        }
        return "redirect:" + safe(back);
    }

    // Only local paths, to avoid open redirects
    private static String safe(String back) {
        return back.matches("/[A-Za-z0-9/_.?=&-]*") && !back.startsWith("//") ? back : "/trading";
    }
}
