package mandatum.web.controller;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import mandatum.web.Favorites;
import mandatum.web.WebUser;
import mandatum.web.client.ChartRange;
import mandatum.web.client.MandatumClient;
import mandatum.web.client.MarketData;
import mandatum.web.client.OpenOrder;
import mandatum.web.client.OwnTrade;
import mandatum.web.view.BookView;
import mandatum.web.view.MarketRow;
import mandatum.web.view.MarketSort;
import mandatum.web.view.Pager;
import mandatum.web.view.PriceChart;

import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class MarketController {
    private static final int SYMBOLS_PAGE = 20;

    private final MarketData market;
    private final MandatumClient client;
    private final Favorites favorites;

    @GetMapping("/market")
    String home() {
        return "redirect:/";
    }

    // q: part of the symbols to show
    @GetMapping("/")
    String market(@AuthenticationPrincipal WebUser user, @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String sort, Model model) {
        var now = Instant.now();
        var order = MarketSort.of(sort);
        var first = favorites.of(user.getName());
        var wanted = q.strip().toUpperCase(Locale.ROOT);
        var rows = market.books().stream()
            .filter(b -> b.symbol().toUpperCase(Locale.ROOT).contains(wanted))
            .map(b -> MarketRow.of(b.summary(), b.decimals(), b.candles(ChartRange.DAY, ChartRange.DAY.from(now)), now))
            .sorted(Comparator.comparing((MarketRow r) -> !first.contains(r.summary().symbol())).thenComparing(order.comparator()))
            .toList();
        var shown = Pager.of(rows, page, SYMBOLS_PAGE, p -> url(p, wanted, order.param()));
        model.addAttribute("pager", shown.pager());
        model.addAttribute("rows", shown.items());
        model.addAttribute("favorites", first);
        model.addAttribute("url", url(shown.pager().page(), wanted, order.param()));
        model.addAttribute("q", q);
        model.addAttribute("sort", order);
        model.addAttribute("sortUrl", url(1, wanted, ""));
        model.addAttribute("unavailable", market.unavailable());
        return "market";
    }

    @PostMapping("/market/{symbol}/favorite")
    String setFavorite(@AuthenticationPrincipal WebUser user, @PathVariable String symbol, @RequestParam boolean favorite, @RequestParam(defaultValue = "/") String back) {
        if (market.book(symbol).isPresent()) favorites.set(user.getName(), symbol, favorite);
        return "redirect:" + TradingController.safe(back);
    }

    private static String url(int page, String q, String sort) {
        return Pager.url("/", q.isEmpty() ? "" : "q=" + URLEncoder.encode(q, StandardCharsets.UTF_8), sort.isEmpty() || sort.equals("symbol") ? "" : "sort=" + sort, Pager.param("page", page));
    }

    @GetMapping("/market/{symbol}")
    String symbol(@AuthenticationPrincipal WebUser user, @PathVariable String symbol, @RequestParam(defaultValue = "0") long group,
                  @RequestParam(defaultValue = "") String range, @RequestParam(defaultValue = "") String chart, Model model, RedirectAttributes redirect) {
        var book = market.book(symbol);
        if (book.isEmpty()) {
            redirect.addFlashAttribute("error", "Unknown symbol: " + symbol);
            return "redirect:/";
        }
        model.addAttribute("book", book.get());
        var chartRange = ChartRange.of(range);
        boolean candles = chart.equals("candles");
        var now = Instant.now();
        model.addAttribute("style", candles ? "candles" : "line");
        model.addAttribute("chart", PriceChart.of(book.get().candles(chartRange, chartRange.from(now)), chartRange, candles, book.get().decimals(), ownTrades(user, symbol, chartRange.from(now)), now));
        model.addAttribute("ranges", ChartRange.values());
        model.addAttribute("view", BookView.of(book.get().depth(), ownOrders(user, symbol), group, book.get().decimals()));
        model.addAttribute("unavailable", market.unavailable());
        // Unless it comes from an order that was not accepted
        if (!model.containsAttribute("order")) model.addAttribute("order", TradingController.OrderInput.EMPTY);
        return "symbol";
    }

    private List<OwnTrade> ownTrades(WebUser user, String symbol, Instant from) {
        if (!user.isTrader()) return List.of();
        try {
            return client.ownTrades(user.getToken(), symbol, from);
        } catch (MandatumClient.RequestFailedException e) {
            return List.of();
        }
    }

    private List<OpenOrder> ownOrders(WebUser user, String symbol) {
        if (!user.isTrader()) return List.of();
        try {
            return client.openOrders(MandatumClient.Trader.own(user.getToken())).stream().filter(o -> o.symbol().equals(symbol)).toList();
        } catch (MandatumClient.RequestFailedException e) {
            return List.of();
        }
    }
}
