package mandatum.web.controller;

import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import mandatum.web.client.ChartRange;
import mandatum.web.client.MarketData;
import mandatum.web.view.BookView;
import mandatum.web.view.MarketRow;
import mandatum.web.view.Pager;
import mandatum.web.view.PriceChart;

import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class MarketController {
    private static final int SYMBOLS_PAGE = 20;

    private final MarketData market;

    @GetMapping("/market")
    String home() {
        return "redirect:/";
    }

    @GetMapping("/")
    String market(@RequestParam(defaultValue = "1") int page, Model model) {
        var now = Instant.now();
        var books = Pager.of(List.copyOf(market.books()), page, SYMBOLS_PAGE, p -> "/?page=" + p);
        model.addAttribute("pager", books.pager());
        model.addAttribute("rows", books.items().stream()
            .map(b -> MarketRow.of(b.summary(), b.candles(ChartRange.DAY, ChartRange.DAY.from(now)), now))
            .toList());
        model.addAttribute("unavailable", market.unavailable());
        return "market";
    }

    @GetMapping("/market/{symbol}")
    String symbol(@PathVariable String symbol, @RequestParam(defaultValue = "0") long group,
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
        model.addAttribute("chart", PriceChart.of(book.get().candles(chartRange, chartRange.from(now)), chartRange, candles, book.get().decimals(), now));
        model.addAttribute("ranges", ChartRange.values());
        model.addAttribute("view", BookView.of(book.get().depth(), group, book.get().decimals()));
        model.addAttribute("unavailable", market.unavailable());
        // Unless it comes from an order that was not accepted
        if (!model.containsAttribute("order")) model.addAttribute("order", TradingController.OrderInput.EMPTY);
        return "symbol";
    }
}
