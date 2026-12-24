package mandatum.web.controller;

import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.ui.Model;

import mandatum.web.client.MandatumClient;
import mandatum.web.client.MarketData;
import mandatum.web.client.OpenOrder;
import mandatum.web.client.Position;
import mandatum.web.view.Pager;
import mandatum.web.view.PositionRow;

import lombok.RequiredArgsConstructor;

// The positions, the open orders and the activity of a trader, for their page and for the one an admin has of them
@Component
@RequiredArgsConstructor
class TraderLists {
    // The parameters of the page. symbol: of the orders and the activity, empty for every one; activity: where each of its pages starts
    record At(Integer positions, Integer orders, List<Long> activity, String symbol) {
        At {
            if (positions == null) positions = 1;
            if (orders == null) orders = 1;
            if (activity == null) activity = List.of();
            if (symbol == null) symbol = "";
        }
    }

    private static final int POSITIONS_PAGE = 10, ORDERS_PAGE = 10, ACTIVITY_PAGE = 10;

    private final MandatumClient client;
    private final MarketData market;

    // path: of the page. Also shown when the exchange is down, to say so
    void add(Model model, String path, MandatumClient.Trader trader, At at) {
        List<Position> held = List.of();
        List<OpenOrder> openOrders = List.of();
        var events = new MandatumClient.Activity(List.of(), null);
        var activity = at.activity();
        var symbol = at.symbol().isEmpty() ? null : at.symbol();
        String unavailable = null;
        try {
            held = client.positions(trader);
            openOrders = client.openOrders(trader).stream().sorted(Comparator.comparingLong(OpenOrder::orderId).reversed()).toList();
            events = client.activity(trader, symbol, activity.isEmpty() ? null : activity.getLast(), ACTIVITY_PAGE);
        } catch (MandatumClient.RequestFailedException e) {
            unavailable = e.getMessage();
        }
        var listed = openOrders.stream().filter(o -> symbol == null || o.symbol().equals(symbol)).toList();
        var positionsPage = Pager.of(PositionRow.of(held, openOrders), at.positions(), POSITIONS_PAGE, p -> url(path, p, at.orders(), activity, at.symbol()));
        int positions = positionsPage.pager().page();
        var ordersPage = Pager.of(listed, at.orders(), ORDERS_PAGE, p -> url(path, positions, p, activity, at.symbol()));
        int orders = ordersPage.pager().page();
        model.addAttribute("path", path);
        model.addAttribute("symbols", market.books().stream().map(MarketData.SymbolBook::symbol).toList());
        model.addAttribute("symbol", symbol);
        model.addAttribute("positions", positionsPage.items());
        model.addAttribute("positionsPager", positionsPage.pager());
        model.addAttribute("openCount", (long) listed.size());
        model.addAttribute("openOrders", ordersPage.items());
        model.addAttribute("ordersPager", ordersPage.pager());
        // Where a cancel goes back to
        model.addAttribute("ordersUrl", url(path, positions, orders, List.of(), at.symbol()));
        model.addAttribute("activity", events.lines());
        model.addAttribute("activityPager", Pager.of(activity, events.next(), a -> url(path, positions, orders, a, at.symbol())));
        model.addAttribute("activityFirst", !activity.isEmpty());
        model.addAttribute("unavailable", unavailable);
    }

    private static String url(String path, int positions, int orders, List<Long> activity, String symbol) {
        return Pager.url(path, symbol.isEmpty() ? "" : "symbol=" + symbol, Pager.param("positions", positions), Pager.param("orders", orders), Pager.param("activity", activity));
    }
}
