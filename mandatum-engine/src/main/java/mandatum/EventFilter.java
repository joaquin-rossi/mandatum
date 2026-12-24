package mandatum;

import java.util.Set;

// symbol: null for every one; types: empty for all of them
public record EventFilter(String symbol, Set<Class<? extends TraderEvent>> types) {
    public static final EventFilter ALL = new EventFilter(null, Set.of());

    public EventFilter {
        types = Set.copyOf(types);
    }

    public static EventFilter in(String symbol) {
        return new EventFilter(symbol, Set.of());
    }

    public boolean includes(TraderEvent event) {
        return (symbol == null || symbol.equals(event.symbol())) && (types.isEmpty() || types.contains(event.getClass()));
    }
}
