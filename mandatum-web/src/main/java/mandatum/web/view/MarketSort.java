package mandatum.web.view;

import java.util.Comparator;
import java.util.Locale;
import java.util.function.Function;

// How the list of symbols is sorted. As a parameter it is the name of the column, with a - before it to go from high to low
public record MarketSort(Column by, boolean descending) {
    public enum Column { SYMBOL, CHANGE, VOLUME, TURNOVER }

    public static MarketSort of(String param) {
        boolean descending = param.startsWith("-");
        var name = descending ? param.substring(1) : param;
        for (var column : Column.values()) {
            if (param(column).equals(name)) return new MarketSort(column, descending);
        }
        return new MarketSort(Column.SYMBOL, false);
    }

    private static String param(Column column) {
        return column.name().toLowerCase(Locale.ROOT);
    }

    public String param() {
        return (descending ? "-" : "") + param(by);
    }

    // What a click on the column leads to: the usual order, or the other one if it already has it
    public String next(String column) {
        var clicked = Column.valueOf(column);
        boolean usual = clicked != Column.SYMBOL;
        return new MarketSort(clicked, by == clicked ? !descending : usual).param();
    }

    // For aria-sort, null if it is not by that column
    public String direction(String column) {
        return by != Column.valueOf(column) ? null : descending ? "descending" : "ascending";
    }

    // Those that did not trade always go last
    public Comparator<MarketRow> comparator() {
        return switch (by) {
            case SYMBOL -> comparing(r -> r.summary().symbol());
            case CHANGE -> comparing(MarketRow::ratio);
            case VOLUME -> comparing(MarketRow::volume);
            case TURNOVER -> comparing(MarketRow::amount);
        };
    }

    private <T extends Comparable<? super T>> Comparator<MarketRow> comparing(Function<MarketRow, T> value) {
        Comparator<T> order = descending ? Comparator.reverseOrder() : Comparator.naturalOrder();
        return Comparator.comparing(value, Comparator.nullsLast(order)).thenComparing(r -> r.summary().symbol());
    }
}
