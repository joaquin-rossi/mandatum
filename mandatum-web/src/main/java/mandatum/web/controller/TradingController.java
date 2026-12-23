package mandatum.web.controller;

import java.io.Serializable;
import java.util.List;
import java.util.function.Supplier;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import jakarta.servlet.http.HttpSession;

import mandatum.web.WebUser;
import mandatum.web.client.MandatumClient;
import mandatum.web.client.MarketData;
import mandatum.web.client.TraderEventLine;
import mandatum.web.client.TraderSession;
import mandatum.web.client.TraderSessions;
import mandatum.web.view.Format;

import lombok.RequiredArgsConstructor;

@Controller
@RequestMapping("/trading")
@RequiredArgsConstructor
public class TradingController {
    // A message about an order, shown as before + link to the order + after
    // selfTrades: the user's other orders that were canceled because this one would have traded with them
    public record OrderNotice(boolean error, String before, long orderId, String after, List<Long> selfTrades) implements Serializable {
        OrderNotice(boolean error, String before, long orderId, String after) {
            this(error, before, orderId, after, List.of());
        }
    }

    // What the order form is filled with after submitting
    public record OrderInput(String symbol, String side, Long price, Long qty) implements Serializable {}

    private final TraderSessions sessions;
    private final MarketData market;
    private final MandatumClient client;

    @GetMapping
    String trading(@AuthenticationPrincipal WebUser user, HttpSession http, Model model) {
        var session = sessions.of(user, http.getId());
        model.addAttribute("trader", session);
        model.addAttribute("activity", activity(user));
        model.addAttribute("symbols", market.symbols());
        return "trading";
    }

    // The page is also shown when the exchange is down, to say so
    private List<TraderEventLine> activity(WebUser user) {
        try {
            return client.activity(user.getToken());
        } catch (MandatumClient.RequestFailedException e) {
            return List.of();
        }
    }

    @PostMapping("/orders")
    String submit(@AuthenticationPrincipal WebUser user, HttpSession http,
                  @RequestParam String symbol, @RequestParam String side,
                  @RequestParam long price, @RequestParam long qty,
                  @RequestParam(defaultValue = "/trading") String back, RedirectAttributes redirect) {
        var accepted = run(redirect, () -> {
            var outcome = sessions.of(user, http.getId()).submit(symbol, side, price, qty);
            var orderId = outcome.result().get("orderId").asLong();
            return outcome.rejection()
                .map(r -> new OrderNotice(true, "", orderId, " rejected: " + Format.reason(r.get("reason").asString())))
                .orElseGet(() -> new OrderNotice(false, "", orderId, " submitted: " + Format.side(side) + " " + Format.number(qty)
                    + " " + symbol + " @ " + Format.number(price), outcome.selfTrades()));
        });
        // Keep the symbol and side for the next order; after an error, everything
        redirect.addFlashAttribute("order", new OrderInput(symbol, side, accepted ? null : price, accepted ? null : qty));
        return "redirect:" + safe(back);
    }

    @PostMapping("/orders/{symbol}/{orderId}/cancel")
    String cancel(@AuthenticationPrincipal WebUser user, HttpSession http,
                  @PathVariable String symbol, @PathVariable long orderId,
                  @RequestParam(defaultValue = "/trading") String back, RedirectAttributes redirect) {
        run(redirect, () -> {
            var outcome = sessions.of(user, http.getId()).cancel(symbol, orderId);
            return outcome.rejection()
                .map(r -> new OrderNotice(true, "Cancel of ", orderId, " rejected: " + Format.reason(r.get("reason").asString())))
                .orElseGet(() -> new OrderNotice(false, "", orderId, " canceled"));
        });
        return "redirect:" + safe(back);
    }

    @PostMapping("/orders/{symbol}/{orderId}/reduce")
    String reduce(@AuthenticationPrincipal WebUser user, HttpSession http,
                  @PathVariable String symbol, @PathVariable long orderId, @RequestParam long qty,
                  @RequestParam(defaultValue = "/trading") String back, RedirectAttributes redirect) {
        run(redirect, () -> {
            var outcome = sessions.of(user, http.getId()).reduce(symbol, orderId, qty);
            return outcome.rejection()
                .map(r -> new OrderNotice(true, "Reduce of ", orderId, " rejected: " + Format.reason(r.get("reason").asString())))
                .orElseGet(() -> new OrderNotice(false, "", orderId, " reduced to " + Format.number(qty)));
        });
        return "redirect:" + safe(back);
    }

    // Whether the exchange accepted it
    private static boolean run(RedirectAttributes redirect, Supplier<OrderNotice> action) {
        try {
            var notice = action.get();
            redirect.addFlashAttribute("notice", notice);
            return !notice.error();
        } catch (TraderSession.CommandFailedException e) {
            redirect.addFlashAttribute("error", e.getMessage());
            return false;
        }
    }

    // Only local paths, to avoid open redirects
    private static String safe(String back) {
        return back.matches("/[A-Za-z0-9/_.-]*") && !back.startsWith("//") ? back : "/trading";
    }
}
