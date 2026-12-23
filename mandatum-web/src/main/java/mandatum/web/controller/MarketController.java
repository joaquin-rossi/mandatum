package mandatum.web.controller;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import mandatum.web.client.MarketData;
import mandatum.web.view.BookView;

import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class MarketController {
    private final MarketData market;

    @GetMapping("/market")
    String home() {
        return "redirect:/";
    }

    @GetMapping("/")
    String market(Model model) {
        model.addAttribute("summaries", market.summaries());
        model.addAttribute("unavailable", market.unavailable());
        return "market";
    }

    @GetMapping("/market/{symbol}")
    String symbol(@PathVariable String symbol, @RequestParam(defaultValue = "1") long group, Model model, RedirectAttributes redirect) {
        var book = market.book(symbol);
        if (book.isEmpty()) {
            redirect.addFlashAttribute("error", "Unknown symbol: " + symbol);
            return "redirect:/";
        }
        model.addAttribute("book", book.get());
        model.addAttribute("view", BookView.of(book.get().depth(), group));
        model.addAttribute("unavailable", market.unavailable());
        return "symbol";
    }
}
