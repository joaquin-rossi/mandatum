package mandatum.web.controller;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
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
import mandatum.web.client.NewOrder;
import mandatum.web.client.OrderInfo;
import mandatum.web.view.Format;
import mandatum.web.view.OrderEstimate;
import mandatum.web.view.Tone;
import mandatum.web.view.Unit;

import lombok.RequiredArgsConstructor;

@Controller
@RequestMapping("/trading")
@RequiredArgsConstructor
public class TradingController {
    // A message about an order, shown as before + link to the order + after
    public record OrderNotice(Tone tone, String before, long orderId, String after, List<Long> selfTrades) implements Serializable {
        OrderNotice(Tone tone, String before, long orderId, String after) {
            this(tone, before, orderId, after, List.of());
        }

        static OrderNotice submitted(MandatumClient.SubmitResponse result, NewOrder order, OrderInfo.Outcome outcome, Unit unit) {
            var terms = Format.side(order.side()) + " " + Format.number(order.qty()) + " " + order.symbol()
                + (order.price() == null ? " at any price" : " @ " + Format.money(unit, order.price()));
            long filled = outcome.filled(), canceled = outcome.canceled();
            if (canceled > 0 && filled == 0) {
                return new OrderNotice(Tone.WARNING, "", result.orderId(), " was canceled: " + terms + (order.trigger() == null ? ", as nothing could trade" : ""), result.selfTrades());
            }
            var text = " submitted: " + terms;
            if (outcome.waiting()) text += ". Waiting for its trigger";
            else if (filled == order.qty()) text += ". Filled";
            else if (filled > 0) text += ". " + Format.number(filled) + " traded, " + Format.number(order.qty() - filled) + (canceled > 0 ? " canceled" : " on the book");
            return new OrderNotice(canceled > 0 ? Tone.WARNING : filled > 0 ? Tone.OK : Tone.INFO, "", result.orderId(), text, result.selfTrades());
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

    private static final String UNAVAILABLE = "Exchange unavailable";

    private final MandatumClient client;
    private final MarketData market;
    private final TraderLists lists;

    @GetMapping
    String trading(@AuthenticationPrincipal WebUser user, TraderLists.At at, Model model) {
        lists.add(model, "/trading", MandatumClient.Trader.own(user.getToken()), at);
        return "trading";
    }

    @PostMapping("/orders")
    String submit(@AuthenticationPrincipal WebUser user,
                  @RequestParam String symbol, OrderInput input, @RequestParam(defaultValue = "/trading") String back, RedirectAttributes redirect) {
        try {
            var book = market.book(symbol).orElseThrow(() -> new MandatumClient.RequestFailedException("Unknown symbol: " + symbol));
            var order = input.order(symbol, book.decimals());
            var result = client.submit(user.getToken(), order);
            // With a trigger it may be waiting, or have fired already
            var outcome = order.trigger() == null ? OrderInfo.Outcome.of(order, result.filled())
                : client.order(user.getToken(), result.orderId()).map(OrderInfo::outcome).orElseThrow();
            redirect.addFlashAttribute("notice", OrderNotice.submitted(result, order, outcome, book.unit()));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("orderError", e.getMessage());
            redirect.addFlashAttribute("order", input);
        }
        return "redirect:" + safe(back);
    }

    // blocked: why it is not worth sending as far as the web knows, which may be late. Null if it is
    @GetMapping("/estimate")
    String estimate(@AuthenticationPrincipal WebUser user, @RequestParam String symbol, OrderInput input, Model model) {
        var book = market.book(symbol);
        if (book.isPresent() && (input.price() != null || !input.canMake())) {
            try {
                var last = book.get().lastTrade() == null ? null : book.get().lastTrade().price();
                var own = client.openOrders(MandatumClient.Trader.own(user.getToken())).stream().filter(o -> o.symbol().equals(symbol)).toList();
                var estimate = OrderEstimate.of(book.get().depth(), last, own, input.order(symbol, book.get().decimals()));
                model.addAttribute("estimate", estimate);
                model.addAttribute("blocked", market.unavailable() != null ? UNAVAILABLE : market.paused() ? "The exchange is paused" : book.get().paused() ? "The symbol is paused"
                    : estimate.refusal() == null ? null : estimate.refusal().startsWith("Rejected") ? "It would be rejected" : "It would be canceled");
                model.addAttribute("unit", book.get().unit());
            } catch (MandatumClient.RequestFailedException e) {
                model.addAttribute("blocked", UNAVAILABLE);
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
            client.cancel(MandatumClient.Trader.own(user.getToken()), orderId);
            redirect.addFlashAttribute("notice", new OrderNotice(Tone.INFO, "", orderId, " canceled"));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("notice", new OrderNotice(Tone.ERROR, "", orderId, " not canceled. " + e.getMessage()));
        }
        return "redirect:" + safe(back);
    }

    // symbol: only the orders in it
    @PostMapping("/orders/cancel")
    String cancelAll(@AuthenticationPrincipal WebUser user, @RequestParam(required = false) String symbol,
                     @RequestParam(defaultValue = "/trading") String back, RedirectAttributes redirect) {
        try {
            int canceled = client.cancelAll(MandatumClient.Trader.own(user.getToken()), symbol);
            redirect.addFlashAttribute("message", canceled(canceled));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("error", "Orders not canceled. " + e.getMessage());
        }
        return "redirect:" + safe(back);
    }

    static String canceled(int count) {
        return count == 1 ? "1 order canceled" : Format.number((long) count) + " orders canceled";
    }

    // qty, price: missing for what does not change
    @PostMapping("/orders/{orderId}/change")
    String change(@AuthenticationPrincipal WebUser user, @PathVariable long orderId, @RequestParam String symbol,
                  @RequestParam(required = false) Long qty, @RequestParam(required = false) BigDecimal price, @RequestParam(defaultValue = "/trading") String back, RedirectAttributes redirect) {
        try {
            if (qty == null && price == null) throw new MandatumClient.RequestFailedException("Write the new quantity, the new price or both");
            var unit = market.book(symbol).orElseThrow(() -> new MandatumClient.RequestFailedException("Unknown symbol: " + symbol)).unit();
            var units = price == null ? null : units(price, unit.decimals());
            var result = client.change(user.getToken(), orderId, qty, units);
            redirect.addFlashAttribute("notice", new OrderNotice(result.filled() > 0 ? Tone.OK : Tone.INFO, "", orderId, " changed to "
                + (qty == null ? "a price of " : Format.number(qty) + (units == null ? "" : " @ ")) + (units == null ? "" : Format.money(unit, units))
                + (result.filled() > 0 ? ". " + Format.number(result.filled()) + " traded" : ""), result.selfTrades()));
        } catch (MandatumClient.RequestFailedException e) {
            redirect.addFlashAttribute("notice", new OrderNotice(Tone.ERROR, "", orderId, " not changed. " + e.getMessage()));
        }
        return "redirect:" + safe(back);
    }

    // Only local paths, to avoid open redirects
    static String safe(String back) {
        return back.matches("/[A-Za-z0-9/_.?=&-]*") && !back.startsWith("//") ? back : "/trading";
    }
}
