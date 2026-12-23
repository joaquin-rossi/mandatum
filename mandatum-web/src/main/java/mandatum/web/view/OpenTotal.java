package mandatum.web.view;

import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;

import mandatum.web.client.OpenOrder;

// How much is left to buy and to sell in the open orders of a symbol
public record OpenTotal(String symbol, long buy, long sell) {
    public static List<OpenTotal> of(List<OpenOrder> orders) {
        return orders.stream().collect(Collectors.groupingBy(OpenOrder::symbol, TreeMap::new, Collectors.toList()))
            .entrySet().stream()
            .map(e -> new OpenTotal(e.getKey(), sum(e.getValue(), "BUY"), sum(e.getValue(), "SELL")))
            .toList();
    }

    private static long sum(List<OpenOrder> orders, String side) {
        return orders.stream().filter(o -> o.side().equals(side)).mapToLong(OpenOrder::remaining).sum();
    }
}
