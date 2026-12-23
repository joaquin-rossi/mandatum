package mandatum.web.view;

import java.util.List;
import java.util.TreeMap;

import mandatum.web.client.OpenOrder;
import mandatum.web.client.Position;

// What a trader has in a symbol, and how much is left to buy and to sell in their open orders
public record PositionRow(String symbol, long net, long openBuy, long openSell) {
    public static List<PositionRow> of(List<Position> positions, List<OpenOrder> orders) {
        var rows = new TreeMap<String, PositionRow>();
        for (var p : positions) rows.put(p.symbol(), new PositionRow(p.symbol(), p.qty(), 0, 0));
        for (var o : orders) {
            boolean buy = o.side().equals("BUY");
            rows.merge(o.symbol(), new PositionRow(o.symbol(), 0, buy ? o.remaining() : 0, buy ? 0 : o.remaining()), PositionRow::plus);
        }
        return List.copyOf(rows.values());
    }

    private PositionRow plus(PositionRow other) {
        return new PositionRow(symbol, net + other.net, openBuy + other.openBuy, openSell + other.openSell);
    }
}
