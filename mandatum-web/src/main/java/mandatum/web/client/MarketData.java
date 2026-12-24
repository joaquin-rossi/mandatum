package mandatum.web.client;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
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
import mandatum.web.view.Unit;

import lombok.RequiredArgsConstructor;

// Public market state, shared by every web user
@Component
@RequiredArgsConstructor
public class MarketData {
    public record Level(long price, long qty) {}
    public record Trade(long id, Instant time, long price, long qty, String takerSide) {}
    public record Summary(String symbol, boolean paused, Level bestBid, Level bestAsk, Trade lastTrade) {}

    private final WebProperties properties;
    private final JsonMapper mapper;
    private final MandatumClient server;
    private final HttpClient client = HttpClient.newHttpClient();
    private final Map<String, SymbolBook> books = new ConcurrentSkipListMap<>();
    // Streams not connected; until one connects, what it brings is missing or old
    private final Set<String> down = ConcurrentHashMap.newKeySet();
    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();
    private final List<Runnable> symbolsListeners = new CopyOnWriteArrayList<>();
    private volatile boolean paused;
    private volatile String announcement;

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        var uri = properties.resolve("/exchange/events");
        down.add(uri.toString());
        SseStream.follow(client, uri, () -> up(uri), () -> down(uri), (type, data) -> {
            var event = mapper.readTree(data);
            if (type.equals("ExchangeStatus")) {
                paused = event.get("paused").asBoolean();
                announcement = event.get("announcement").asStringOpt().orElse(null);
                changed(null);
                return;
            }
            var symbol = event.get("symbol").asString();
            var book = follow(symbol);
            if (event.has("decimals")) book.decimals = event.get("decimals").asInt();
            if (event.has("currency")) {
                book.currency = event.get("currency").get("code").asString();
                book.currencySign = event.get("currency").get("sign").asString();
            }
            if (event.has("paused")) book.paused = event.get("paused").asBoolean();
            changed(symbol);
            symbolsListeners.forEach(Runnable::run);
        });
    }

    // Called when there is a new symbol, or one is paused or resumed
    public void onSymbolsChange(Runnable listener) {
        symbolsListeners.add(listener);
    }

    // Called with the symbol that changed, or null when it is the availability or the status of the exchange, which all pages show
    public void onChange(Consumer<String> listener) {
        listeners.add(listener);
    }

    // Null when the market data is up to date
    public String unavailable() {
        return down.isEmpty() ? null : "No market data from the exchange";
    }

    // The whole exchange, whatever each symbol has
    public boolean paused() {
        return paused;
    }

    // What the exchange tells everybody, null if nothing
    public String announcement() {
        return announcement;
    }

    public Collection<SymbolBook> books() {
        return Collections.unmodifiableCollection(books.values());
    }

    public Optional<SymbolBook> book(String symbol) {
        return Optional.ofNullable(books.get(symbol));
    }

    private SymbolBook follow(String symbol) {
        var book = new SymbolBook(symbol);
        var followed = books.putIfAbsent(symbol, book);
        if (followed != null) return followed;

        var uri = properties.resolve("/symbols/" + symbol + "/events?types=LevelUpdated,Trade");
        down.add(uri.toString());
        SseStream.follow(client, uri, () -> {
            load(book);
            up(uri);
        }, () -> down(uri), (type, data) -> {
            var event = mapper.readTree(data);
            switch (type) {
                case "LevelUpdated" -> book.level(event.get("side").asString(), event.get("price").asLong(), event.get("qty").asLong());
                case "Trade" -> book.trade(new Trade(event.get("tradeId").asLong(), Instant.parse(event.get("time").asString()), event.get("fill").get("price").asLong(),
                    event.get("fill").get("qty").asLong(), event.get("takerSide").asString()));
                default -> {}
            }
            changed(symbol);
        });
        return book;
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
            book.candles(range, server.candles(book.symbol(), range, range.from(Instant.now())));
        }
        for (var t : server.trades(book.symbol(), 1)) {
            book.lastTrade(new Trade(t.tradeId(), t.time(), t.fill().price(), t.fill().qty(), t.takerSide()));
        }
    }

    public record Depth(List<Level> bids, List<Level> asks) {}

    public static class SymbolBook {
        private final String symbol;
        private final TreeMap<Long, Long> bids = new TreeMap<>(Comparator.reverseOrder());
        private final TreeMap<Long, Long> asks = new TreeMap<>();
        private final Map<ChartRange, CandleSeries> candles = new EnumMap<>(ChartRange.class);
        private Trade lastTrade;
        // How many of the last digits of the prices are written after the point
        private volatile int decimals;
        private volatile String currency = "", currencySign = "";
        private volatile boolean paused;

        SymbolBook(String symbol) {
            this.symbol = symbol;
            for (var range : ChartRange.values()) candles.put(range, new CandleSeries(range));
        }

        public String symbol() {
            return symbol;
        }

        public Unit unit() {
            return new Unit(decimals, currency, currencySign);
        }

        public int decimals() {
            return decimals;
        }

        // It takes no new orders
        public boolean paused() {
            return paused;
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
            lastTrade(trade);
        }

        // Not for the candles: the trades between theirs and this one are still to come
        synchronized void lastTrade(Trade trade) {
            if (lastTrade == null || trade.id() > lastTrade.id()) lastTrade = trade;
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

        public synchronized Summary summary() {
            return new Summary(symbol, paused, first(bids), first(asks), lastTrade);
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
