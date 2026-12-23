package mandatum.web.client;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import mandatum.web.WebProperties;

import lombok.RequiredArgsConstructor;

// Public market state, shared by every web user. Followed from mandatum-server with a technical user.
@Component
@RequiredArgsConstructor
public class MarketData {
    public record Level(long price, long qty) {}
    public record Trade(long id, Instant time, long price, long qty, String aggressorSide) {}
    // The trades of one second: in a busy market, one by one they could not be read. The price is the last
    // one's, and so are the id and the side.
    public record TradeGroup(long id, Instant time, long price, long low, long high, long qty, long count, String aggressorSide) {
        static TradeGroup of(Trade t) {
            return new TradeGroup(t.id(), t.time(), t.price(), t.price(), t.price(), t.qty(), 1, t.aggressorSide());
        }

        TradeGroup plus(Trade t) {
            return new TradeGroup(t.id(), time, t.price(), Math.min(low, t.price()), Math.max(high, t.price()), qty + t.qty(), count + 1, t.aggressorSide());
        }

        // The same for the whole second, unlike the id
        public long second() {
            return time.getEpochSecond();
        }
    }
    public record Summary(String symbol, Level bestBid, Level bestAsk, Trade lastTrade) {}

    private static final int MAX_TRADE_GROUPS = 20;
    private static final int LOADED_TRADES = 500;

    private final WebProperties properties;
    private final JsonMapper mapper;
    private final MandatumClient server;
    private final HttpClient client = HttpClient.newHttpClient();
    private final Map<String, SymbolBook> books = new ConcurrentSkipListMap<>();
    // Streams not connected; until one connects, what it brings is missing or old
    private final Set<String> down = ConcurrentHashMap.newKeySet();
    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        var uri = properties.resolve("/exchange/events");
        down.add(uri.toString());
        SseStream.follow(client, uri, this::authorization, () -> up(uri), () -> down(uri), (type, data) -> {
            if (type.equals("SymbolCreated")) {
                var symbol = mapper.readTree(data).get("symbol").asString();
                follow(symbol);
                changed(symbol);
            }
        });
    }

    // Called with the symbol that changed, or null when what changed is the availability, which all pages show
    public void onChange(Consumer<String> listener) {
        listeners.add(listener);
    }

    // Null when the market data is up to date
    public String unavailable() {
        return down.isEmpty() ? null : "No market data from the exchange";
    }

    public List<Summary> summaries() {
        return books.values().stream().map(SymbolBook::summary).toList();
    }

    public Collection<SymbolBook> books() {
        return Collections.unmodifiableCollection(books.values());
    }

    public Optional<SymbolBook> book(String symbol) {
        return Optional.ofNullable(books.get(symbol));
    }

    private void follow(String symbol) {
        var book = new SymbolBook(symbol);
        if (books.putIfAbsent(symbol, book) != null) return;

        var uri = properties.resolve("/symbols/" + symbol + "/events?types=LevelUpdated,Trade");
        down.add(uri.toString());
        SseStream.follow(client, uri, this::authorization, () -> {
            load(book);
            up(uri);
        }, () -> down(uri), (type, data) -> {
            var event = mapper.readTree(data);
            switch (type) {
                case "LevelUpdated" -> book.level(event.get("side").asString(), event.get("price").asLong(), event.get("qty").asLong());
                case "Trade" -> book.trade(new Trade(event.get("tradeId").asLong(), Instant.now(), event.get("fill").get("price").asLong(),
                    event.get("fill").get("qty").asLong(), event.get("aggressorSide").asString()));
                default -> {}
            }
            changed(symbol);
        });
    }

    private void up(URI uri) {
        if (down.remove(uri.toString())) changed(null);
    }

    private void down(URI uri) {
        if (down.add(uri.toString())) changed(null);
    }

    private void changed(String symbol) {
        listeners.forEach(l -> l.accept(symbol));
    }

    // The stream sends the current levels, but not the past trades. Those made since it was
    // opened are in both, and in the candles too; they have the same id.
    private void load(SymbolBook book) {
        book.reset();
        for (var range : ChartRange.values()) {
            book.candles(range, server.candles(token(), book.symbol(), range, range.from(Instant.now())));
        }
        for (var t : server.trades(token(), book.symbol(), LOADED_TRADES).reversed()) {
            book.trade(new Trade(t.tradeId(), t.time(), t.fill().price(), t.fill().qty(), t.aggressorSide()));
        }
    }

    private String authorization() {
        return MandatumClient.bearer(token());
    }

    private String token() {
        return server.token(properties.marketUser(), properties.marketPassword()).token();
    }

    public record Depth(List<Level> bids, List<Level> asks) {}

    public static class SymbolBook {
        private final String symbol;
        private final TreeMap<Long, Long> bids = new TreeMap<>(Comparator.reverseOrder());
        private final TreeMap<Long, Long> asks = new TreeMap<>();
        // Newest first
        private final Deque<TradeGroup> trades = new ArrayDeque<>();
        private final Map<ChartRange, CandleSeries> candles = new EnumMap<>(ChartRange.class);
        private Trade lastTrade;

        SymbolBook(String symbol) {
            this.symbol = symbol;
            for (var range : ChartRange.values()) candles.put(range, new CandleSeries(range));
        }

        public String symbol() {
            return symbol;
        }

        // The level snapshot is resent on reconnect, so start from an empty book
        synchronized void reset() {
            bids.clear();
            asks.clear();
        }

        synchronized void level(String side, long price, long qty) {
            var levels = side.equals("BUY") ? bids : asks;
            if (qty == 0) levels.remove(price);
            else levels.put(price, qty);
        }

        synchronized void candles(ChartRange range, List<Candle> loaded) {
            candles.get(range).load(loaded);
        }

        synchronized void trade(Trade trade) {
            candles.values().forEach(c -> c.add(trade));
            if (lastTrade != null && trade.id() <= lastTrade.id()) return;
            lastTrade = trade;
            var last = trades.peekFirst();
            if (last != null && last.second() == trade.time().getEpochSecond()) {
                trades.pollFirst();
                trades.addFirst(last.plus(trade));
            } else {
                trades.addFirst(TradeGroup.of(trade));
                if (trades.size() > MAX_TRADE_GROUPS) trades.pollLast();
            }
        }

        public synchronized List<Level> bids() {
            return levels(bids);
        }

        public synchronized List<Level> asks() {
            return levels(asks);
        }

        // Both sides at the same instant
        public synchronized Depth depth() {
            return new Depth(levels(bids), levels(asks));
        }

        public synchronized List<Candle> candles(ChartRange range, Instant from) {
            return candles.get(range).since(from);
        }

        public synchronized Trade lastTrade() {
            return lastTrade;
        }

        public synchronized List<TradeGroup> trades() {
            return List.copyOf(trades);
        }

        public synchronized Summary summary() {
            return new Summary(symbol, first(bids), first(asks), lastTrade);
        }

        private static List<Level> levels(TreeMap<Long, Long> side) {
            var levels = new ArrayList<Level>();
            side.forEach((price, qty) -> levels.add(new Level(price, qty)));
            return Collections.unmodifiableList(levels);
        }

        private static Level first(TreeMap<Long, Long> side) {
            var e = side.firstEntry();
            return e == null ? null : new Level(e.getKey(), e.getValue());
        }
    }
}
