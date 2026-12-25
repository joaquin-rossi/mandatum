package mandatum.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import mandatum.CancelReason;
import mandatum.Candle;
import mandatum.Currency;
import mandatum.EventFilter;
import mandatum.Exchange;
import mandatum.ExchangeEvent;
import mandatum.HistoryGoneException;
import mandatum.Order;
import mandatum.OrderDetails;
import mandatum.OrderDetails.Status;
import mandatum.Position;
import mandatum.PriceQty;
import mandatum.RejectReason;
import mandatum.Side;
import mandatum.TraderConnection;
import mandatum.TraderEvent;
import mandatum.TraderUpdate;
import mandatum.Trigger;

import static mandatum.Side.BUY;
import static mandatum.Side.SELL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteJournalTest {
    private static final List<String> SYMBOLS = List.of("SPY", "QQQ", "IWM");
    private static final List<String> TRADERS = List.of("alice", "bob", "carol");

    @TempDir
    Path dir;
    private Path file;
    private volatile Instant now = Instant.parse("2026-03-01T12:00:00Z");

    @BeforeEach
    void setUp() {
        file = dir.resolve("test.db");
    }

    private static Order order(Side side, long price, long qty) {
        return new Order(side, new PriceQty(price, qty));
    }

    private static long query(Path file, String sql) throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
            var statement = connection.createStatement();
            var row = statement.executeQuery(sql)) {
            return row.next() ? row.getLong(1) : -1;
        }
    }

    private static void execute(Path file, String... statements) throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file); var statement = connection.createStatement()) {
            for (var sql : statements) statement.execute(sql);
        }
    }

    private Path historyOf(String day) {
        return dir.resolve("history").resolve(day + ".db");
    }

    private List<String> historyFiles() throws IOException {
        try (var files = Files.list(dir.resolve("history"))) {
            return files.map(f -> f.getFileName().toString()).sorted().toList();
        }
    }

    private Exchange open() {
        return new ExchangeImpl(file, () -> now);
    }

    // Everything that can be read
    private static List<Object> contents(Exchange exchange) {
        var contents = new ArrayList<Object>(List.of(books(exchange)));
        for (var name : TRADERS) {
            var events = exchange.history().events(name, 10_000);
            contents.add(events);
            contents.add(exchange.history().positions(name));
            contents.add(exchange.history().openOrders(name));
            contents.add(events.stream().map(c -> exchange.history().order(name, c.event().orderId())).toList());
        }
        for (var symbol : SYMBOLS) {
            contents.add(exchange.history().trades("alice", symbol, 10_000));
            contents.add(exchange.history().candles(symbol, Duration.ofMinutes(5), Instant.EPOCH));
            contents.add(exchange.history().candles(symbol, Duration.ofSeconds(1), Instant.EPOCH));
        }
        return contents;
    }

    private static Map<String, List<BookEvent.Opened>> books(Exchange exchange) {
        var books = new HashMap<String, List<BookEvent.Opened>>();
        for (var book : ((ExchangeImpl) exchange).books()) books.put(book.symbol(), book.restingOrders());
        return books;
    }

    private static void operate(Exchange exchange, int operations, long seed) {
        var random = new Random(seed);
        var connections = new ArrayList<TraderConnection>();
        for (var name : TRADERS) connections.add(exchange.connectTrader(name));
        long lastId = 0;
        for (int i = 0; i < operations; i++) {
            var trader = connections.get(random.nextInt(connections.size()));
            var symbol = SYMBOLS.get(random.nextInt(SYMBOLS.size()));
            long id = Math.max(0, lastId - random.nextInt(20));
            long price = 95L + random.nextInt(10);
            switch (random.nextInt(14)) {
                case 0, 1 -> trader.cancel(symbol, id);
                case 2, 3 -> trader.reduce(symbol, id, random.nextInt(10));
                case 4, 5 -> trader.replace(symbol, id, random.nextBoolean() ? null : 1L + random.nextInt(20), random.nextBoolean() ? null : price);
                case 6, 7, 8 -> {
                    boolean canMake = random.nextBoolean(), above = random.nextBoolean();
                    lastId = trader.submit(symbol, new Order(random.nextBoolean() ? BUY : SELL, 10, canMake || random.nextBoolean() ? price : null, true, canMake,
                        random.nextInt(4), null, new Trigger(above ? 100L + random.nextInt(4) : null, above ? null : 100L - random.nextInt(4)))).orderId();
                }
                default -> lastId = trader.submit(symbol, order(random.nextBoolean() ? BUY : SELL, price, 1 + random.nextInt(20))).orderId();
            }
        }
        connections.forEach(TraderConnection::close);
    }

    @Test
    void everythingIsTheSameAfterReopening() {
        Map<String, List<BookEvent.Opened>> books;
        var events = new HashMap<String, Object>();
        try (var exchange = Exchange.open(file)) {
            SYMBOLS.forEach(exchange.admin()::createSymbol);
            operate(exchange, 500, 1);
            books = books(exchange);
            for (var name : TRADERS) events.put(name, exchange.history().events(name, 1_000));
        }
        assertFalse(books.get("SPY").isEmpty());

        // Twice, going on in between
        try (var exchange = Exchange.open(file)) {
            assertEquals(books, books(exchange));
            for (var name : TRADERS) assertEquals(events.get(name), exchange.history().events(name, 1_000));
            operate(exchange, 200, 2);
            books = books(exchange);
        }
        try (var exchange = Exchange.open(file)) {
            assertEquals(books, books(exchange));
        }
    }

    @Test
    void symbolsKeepTheirOrder() {
        try (var exchange = Exchange.open(file)) {
            SYMBOLS.forEach(exchange.admin()::createSymbol);
        }
        try (var exchange = Exchange.open(file)) {
            var created = new ArrayList<String>();
            exchange.subscribe(e -> {
                if (e instanceof ExchangeEvent.SymbolCreated s) created.add(s.symbol());
            });
            assertEquals(SYMBOLS, created);
        }
    }

    private static List<ExchangeEvent> symbols(Exchange exchange) {
        var symbols = new ArrayList<ExchangeEvent>();
        exchange.subscribe(e -> {
            if (!(e instanceof ExchangeEvent.ExchangeStatus)) symbols.add(e);
        });
        return symbols;
    }

    @Test
    void symbolsKeepTheirDecimalsAndCurrency() {
        try (var exchange = Exchange.open(file)) {
            exchange.admin().createSymbol("SPY", 2);
            exchange.admin().createSymbol("QQQ");
            exchange.admin().setDecimals("QQQ", 4);
            exchange.admin().createSymbol("SAP", 2, new Currency("EUR", "€"));
            exchange.admin().createSymbol("SONY");
            exchange.admin().setCurrency("SONY", new Currency("JPY", "¥"));
        }
        try (var exchange = Exchange.open(file)) {
            assertEquals(List.of(new ExchangeEvent.SymbolCreated("SPY", 2, Currency.USD, false), new ExchangeEvent.SymbolCreated("QQQ", 4, Currency.USD, false),
                new ExchangeEvent.SymbolCreated("SAP", 2, new Currency("EUR", "€"), false), new ExchangeEvent.SymbolCreated("SONY", 0, new Currency("JPY", "¥"), false)), symbols(exchange));
        }
    }

    @Test
    void aPausedExchangeStaysPaused() {
        try (var exchange = Exchange.open(file)) {
            exchange.admin().createSymbol("SPY");
            exchange.admin().setPaused(true);
            exchange.admin().setAnnouncement("Closed tomorrow");
        }
        try (var exchange = Exchange.open(file); var alice = exchange.connectTrader("alice")) {
            var events = new ArrayList<ExchangeEvent>();
            exchange.subscribe(events::add);
            assertEquals(List.of(new ExchangeEvent.ExchangeStatus(true, "Closed tomorrow"), new ExchangeEvent.SymbolCreated("SPY", 0, Currency.USD, false)), events);
            assertEquals(RejectReason.EXCHANGE_PAUSED, alice.submit("SPY", order(BUY, 1, 1)).rejection());
            exchange.admin().setPaused(false);
            assertNull(alice.submit("SPY", order(BUY, 1, 1)).rejection());
        }
    }

    @Test
    void aPausedSymbolStaysPaused() {
        try (var exchange = Exchange.open(file)) {
            List.of("SPY", "QQQ").forEach(exchange.admin()::createSymbol);
            exchange.admin().setPaused("QQQ", true);
        }
        try (var exchange = Exchange.open(file); var alice = exchange.connectTrader("alice")) {
            assertEquals(List.of(new ExchangeEvent.SymbolCreated("SPY", 0, Currency.USD, false), new ExchangeEvent.SymbolCreated("QQQ", 0, Currency.USD, true)), symbols(exchange));
            assertEquals(RejectReason.SYMBOL_PAUSED, alice.submit("QQQ", order(BUY, 1, 1)).rejection());
            exchange.admin().setPaused("QQQ", false);
        }
        try (var exchange = Exchange.open(file); var alice = exchange.connectTrader("alice")) {
            assertNull(alice.submit("QQQ", order(BUY, 1, 1)).rejection());
        }
    }

    @Test
    void idsAreNotReused() {
        long rejected;
        try (var exchange = Exchange.open(file); var alice = exchange.connectTrader("alice"); var bob = exchange.connectTrader("bob")) {
            exchange.admin().createSymbol("SPY");
            alice.submit("SPY", order(SELL, 100, 1));
            bob.submit("SPY", order(BUY, 100, 1));
            // Not an id that was given
            alice.cancel("SPY", 1_000);
            rejected = alice.submit("XXX", order(SELL, 100, 1)).orderId();
        }
        try (var exchange = Exchange.open(file); var alice = exchange.connectTrader("alice"); var bob = exchange.connectTrader("bob")) {
            assertEquals(rejected + 1, alice.submit("SPY", order(SELL, 100, 1)).orderId());
            bob.submit("SPY", order(BUY, 100, 1));
            assertTrue(exchange.history().trade("alice", 1).isPresent());
        }
    }

    @Test
    void operationsAreOnDiskBeforeAnyoneIsTold() throws Exception {
        try (var exchange = Exchange.open(file); var alice = exchange.connectTrader("alice")) {
            exchange.admin().createSymbol("SPY");
            var today = historyOf(HistoryWriter.day(Instant.now()).toString());
            var whenNotified = new ArrayList<Long>();
            alice.subscribe(e -> {
                try {
                    whenNotified.add(query(today, "SELECT count(*) FROM \"order\""));
                } catch (SQLException ex) {
                    throw new IllegalStateException(ex);
                }
            });
            alice.submit("SPY", order(SELL, 100, 1));

            assertEquals(List.of(1L), whenNotified);
            assertEquals(1, query(file, "SELECT count(*) FROM open_order"));
        }
    }

    @Test
    void manyTradersAtOnce() throws Exception {
        Map<String, List<BookEvent.Opened>> books;
        try (var exchange = Exchange.open(file); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            exchange.admin().createSymbol("SPY");
            var tasks = new ArrayList<Callable<Void>>();
            for (int t = 0; t < 16; t++) {
                var name = "trader" + t;
                var random = new Random(t);
                tasks.add(() -> {
                    try (var trader = exchange.connectTrader(name)) {
                        for (int i = 0; i < 50; i++) {
                            long id = trader.submit("SPY", order(random.nextBoolean() ? BUY : SELL, 98 + random.nextInt(5), 1 + random.nextInt(9))).orderId();
                            if (random.nextInt(4) == 0) trader.cancel("SPY", id);
                        }
                    }
                    return null;
                });
            }
            for (var result : threads.invokeAll(tasks)) result.get();
            books = books(exchange);
        }
        // Including the priority, which is not the order of the ids
        try (var exchange = Exchange.open(file)) {
            assertEquals(books, books(exchange));
        }
        for (var name : historyFiles()) assertEquals(0, query(dir.resolve("history").resolve(name), "SELECT count(*) FROM trade WHERE taker = maker"));
    }

    // Each kind of event is in its own table, and those of several threads are recorded together
    @Test
    void readingWhileThingsHappenLeavesNoGaps() throws Exception {
        try (var exchange = Exchange.open(file); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            exchange.admin().createSymbol("SPY");
            var alice = exchange.connectTrader("alice");
            var operations = CompletableFuture.allOf(IntStream.range(0, 16).mapToObj(t -> CompletableFuture.runAsync(() -> {
                for (int i = 0; i < 200; i++) alice.cancel("SPY", alice.submit("SPY", order(SELL, 100, 1)).orderId());
            }, threads)).toArray(CompletableFuture[]::new));
            var read = new ArrayList<Long>();
            var backwards = new ArrayList<List<Long>>();
            while (!operations.isDone()) {
                exchange.history().eventsAfter("alice", read.isEmpty() ? -1 : read.getLast(), 500).forEach(c -> read.add(c.id()));
                backwards.add(exchange.history().events("alice", Long.MAX_VALUE, 20).stream().map(OrderDetails.Change::id).toList().reversed());
            }
            operations.get();

            var all = new ArrayList<Long>();
            for (long last = -1; all.isEmpty() || all.getLast() != last;) {
                if (!all.isEmpty()) last = all.getLast();
                exchange.history().eventsAfter("alice", last, 500).forEach(c -> all.add(c.id()));
            }
            assertEquals(all.subList(0, read.size()), read);
            for (var ids : backwards) {
                if (ids.isEmpty()) continue;
                int end = all.indexOf(ids.getLast()) + 1;
                assertEquals(all.subList(end - ids.size(), end), ids);
            }
        }
    }

    @Test
    void onlyOneExchangePerFile() {
        try (var exchange = Exchange.open(file)) {
            assertThrows(IllegalStateException.class, () -> Exchange.open(file));
        }
        Exchange.open(file).close();
    }

    @Test
    void acceptsNothingOnceClosed() {
        var exchange = Exchange.open(file);
        exchange.admin().createSymbol("SPY");
        var alice = exchange.connectTrader("alice");
        exchange.close();

        assertThrows(IllegalStateException.class, () -> alice.submit("SPY", order(SELL, 100, 1)));
        assertThrows(IllegalStateException.class, exchange::check);
    }

    @Test
    void aFailedWriteStopsTheExchange() throws SQLException {
        try (var exchange = open(); var alice = exchange.connectTrader("alice")) {
            exchange.admin().createSymbol("SPY");
            alice.submit("SPY", order(SELL, 100, 1));
            var events = new ArrayList<TraderEvent>();
            alice.subscribe(events::add);
            events.clear();
            execute(historyOf("2026-03-01"), "DROP TABLE trade");

            try (var bob = exchange.connectTrader("bob")) {
                exchange.check();
                assertThrows(IllegalStateException.class, () -> bob.submit("SPY", order(BUY, 100, 1)));
                assertThrows(IllegalStateException.class, () -> bob.submit("SPY", order(BUY, 100, 1)));
                assertThrows(IllegalStateException.class, exchange::check);
            }
            assertEquals(List.of(), events);
        }
        // The whole operation was undone
        assertEquals(1, query(historyOf("2026-03-01"), "SELECT count(*) FROM \"order\""));
    }

    @Test
    void theHistoryHasAFilePerDay() throws Exception {
        now = Instant.parse("2026-03-01T23:59:59.999999Z");
        long id;
        List<Object> contents;
        try (var exchange = open()) {
            SYMBOLS.forEach(exchange.admin()::createSymbol);
            exchange.admin().createSymbol("DIA");
            operate(exchange, 200, 1);
            try (var dave = exchange.connectTrader("dave")) {
                id = dave.submit("DIA", order(BUY, 1, 3)).orderId();
            }
            now = now.plusNanos(1_000);
            operate(exchange, 200, 2);
            // Nothing on the next day, and then an hour back
            now = now.plus(Duration.ofDays(2));
            operate(exchange, 200, 3);
            now = now.minus(Duration.ofHours(1));
            operate(exchange, 200, 4);
            try (var dave = exchange.connectTrader("dave")) {
                dave.cancel("DIA", id);
            }

            assertTrue(historyFiles().containsAll(List.of("2026-03-01.db", "2026-03-02.db", "2026-03-04.db")));
            assertEquals(List.of(new TraderEvent.Canceled("DIA", id, 3, CancelReason.REQUESTED), new TraderEvent.Submitted("DIA", id, order(BUY, 1, 3))),
                exchange.history().order("dave", id).orElseThrow().changes().reversed().stream().map(OrderDetails.Change::event).toList());
            assertEquals(2, exchange.history().events("dave", 10).size());
            contents = contents(exchange);
        }
        assertEquals(List.of("2026-03-01.db", "2026-03-02.db", "2026-03-04.db"), historyFiles());
        assertEquals(contents, contentsAfterReopening());

        // As much as one asks for, whatever the day
        try (var exchange = open()) {
            var all = exchange.history().events("alice", 10_000);
            var pages = new ArrayList<OrderDetails.Change>();
            while (pages.size() < all.size()) {
                pages.addAll(exchange.history().events("alice", pages.isEmpty() ? Long.MAX_VALUE : pages.getLast().id(), 37));
            }
            assertEquals(all, pages);
            var ofSymbol = all.stream().filter(c -> c.event().symbol().equals("SPY")).toList();
            assertTrue(ofSymbol.size() > 20);
            pages.clear();
            while (pages.size() < ofSymbol.size()) {
                pages.addAll(exchange.history().events("alice", EventFilter.in("SPY"), pages.isEmpty() ? Long.MAX_VALUE : pages.getLast().id(), 7));
            }
            assertEquals(ofSymbol, pages);
            var trades = exchange.history().trades("alice", "SPY", 10_000);
            assertTrue(trades.size() > 20);
            for (int limit = 1; limit < trades.size(); limit += 7) assertEquals(trades.subList(0, limit), exchange.history().trades("alice", "SPY", limit));
            for (var trade : trades) assertEquals(trade, exchange.history().trade("alice", trade.tradeId()).orElseThrow());
        }
    }

    private List<Object> contentsAfterReopening() {
        try (var exchange = open()) {
            return contents(exchange);
        }
    }

    @Test
    void theFileOfAPastDayCanBeMovedAway() throws Exception {
        try (var exchange = open(); var alice = exchange.connectTrader("alice"); var bob = exchange.connectTrader("bob")) {
            exchange.admin().createSymbol("SPY");
            long first = alice.submit("SPY", order(SELL, 100, 5)).orderId();
            bob.submit("SPY", order(BUY, 100, 1));
            now = now.plus(Duration.ofDays(1));
            long second = bob.submit("SPY", order(BUY, 100, 1)).orderId();
            assertTrue(exchange.history().trade("alice", 0).isPresent());

            // Complete by itself
            var away = Files.createDirectory(dir.resolve("away")).resolve("2026-03-01.db");
            Files.move(historyOf("2026-03-01"), away);
            assertEquals(1, query(away, "SELECT count(*) FROM trade"));

            assertEquals(Optional.empty(), exchange.history().order("alice", first));
            assertEquals(Optional.empty(), exchange.history().trade("alice", 0));
            assertEquals(1, exchange.history().trades("alice", "SPY", 10).size());
            assertEquals(Status.FILLED, exchange.history().order("bob", second).orElseThrow().status());
            // What it led to is still there
            assertEquals(List.of(new Position("SPY", -2)), exchange.history().positions("alice"));
            assertEquals(3, exchange.history().openOrders("alice").getFirst().order().qty());

            Files.move(away, historyOf("2026-03-01"));
            assertTrue(exchange.history().trade("alice", 0).isPresent());
        }
    }

    @Test
    void theDayGoesOnIfItsFileIsDeleted() throws Exception {
        try (var exchange = open(); var alice = exchange.connectTrader("alice")) {
            exchange.admin().createSymbol("SPY");
            alice.submit("SPY", order(SELL, 100, 5));
        }
        Files.delete(historyOf("2026-03-01"));

        try (var exchange = open(); var alice = exchange.connectTrader("alice")) {
            assertEquals(1, exchange.history().openOrders("alice").size());
            long id = alice.submit("SPY", order(SELL, 100, 5)).orderId();
            assertEquals(1, id);
            assertTrue(exchange.history().order("alice", id).isPresent());
            assertEquals(1, exchange.history().events("alice", 10).size());
        }
    }

    @Test
    void whatTheStateLacksIsTakenFromTheHistory() throws Exception {
        var older = dir.resolve("older.db");
        List<Object> contents;
        try (var exchange = open()) {
            SYMBOLS.forEach(exchange.admin()::createSymbol);
            operate(exchange, 100, 1);
        }
        Files.copy(file, older);
        try (var exchange = open(); var alice = exchange.connectTrader("alice"); var bob = exchange.connectTrader("bob")) {
            operate(exchange, 200, 2);
            now = now.plus(Duration.ofDays(1));
            operate(exchange, 200, 3);
            alice.submit("SPY", new Order(SELL, 2, 200L, true, true, 0, now.plusSeconds(60), null));
            alice.submit("SPY", new Order(SELL, 2, 200L, false, true, 0, now.plusSeconds(3_600), null));
            bob.submit("SPY", new Order(BUY, 1_000, 150L, true, false, 1, null, null));
            contents = contents(exchange);
        }
        Files.move(older, file, StandardCopyOption.REPLACE_EXISTING);

        assertEquals(contents, contentsAfterReopening());
        assertEquals(contents, contentsAfterReopening());
    }

    @Test
    void triggersFireAfterReopening() {
        try (var exchange = open(); var alice = exchange.connectTrader("alice"); var bob = exchange.connectTrader("bob")) {
            exchange.admin().createSymbol("SPY");
            alice.submit("SPY", order(SELL, 100, 1));
            bob.submit("SPY", order(BUY, 100, 1));
            alice.submit("SPY", new Order(SELL, 5, 97L, true, true, 0, null, new Trigger(null, 98L)));
        }
        try (var exchange = open(); var bob = exchange.connectTrader("bob")) {
            assertEquals(List.of(), books(exchange).get("SPY"));
            // The price of the last trade is known, too
            bob.submit("SPY", new Order(BUY, 2, 98L, true, true, 0, null, new Trigger(100L, null)));
            assertEquals(98, books(exchange).get("SPY").getFirst().order().price());
            try (var carol = exchange.connectTrader("carol")) {
                carol.submit("SPY", order(SELL, 98, 1));
            }
            assertEquals(List.of(new Position("SPY", 3)), exchange.history().positions("bob"));
            assertEquals(4, exchange.history().openOrders("alice").getFirst().order().qty());
        }
    }

    @Test
    void eventsAreFollowedAcrossDays() throws IOException {
        try (var exchange = open(); var alice = exchange.connectTrader("alice")) {
            exchange.admin().createSymbol("SPY");
            for (int day = 0; day < 3; day++) {
                for (int i = 0; i < 400; i++) alice.cancel("SPY", alice.submit("SPY", order(BUY, 1, 1)).orderId());
                now = now.plus(Duration.ofDays(1));
            }
        }
        try (var exchange = open(); var alice = exchange.connectTrader("alice")) {
            var updates = new ArrayList<TraderUpdate>();
            alice.follow(99L, updates::add);
            assertEquals(2_400 - 100 + 1, updates.size());
            for (int i = 0; i < updates.size() - 1; i++) assertEquals(100 + i, updates.get(i).id());

            Files.delete(historyOf("2026-03-01"));
            assertThrows(HistoryGoneException.class, () -> alice.follow(798L, updates::add));
            assertThrows(HistoryGoneException.class, () -> exchange.history().trades(HistoryWriter.day(Instant.parse("2026-03-01T00:00:00Z")), t -> {}));
            // Nothing after it was in that day
            updates.clear();
            alice.follow(799L, updates::add);
            assertEquals(1_601, updates.size());
        }
    }

    // Version 7 had no triggers, nor could orders be replaced
    @Test
    void upgradesFromTheFirstVersionWithTheHistoryApart() throws Exception {
        List<Object> contents;
        try (var exchange = open(); var alice = exchange.connectTrader("alice"); var bob = exchange.connectTrader("bob")) {
            SYMBOLS.forEach(exchange.admin()::createSymbol);
            for (int i = 1; i < 50; i++) {
                alice.submit("SPY", order(i % 2 == 0 ? SELL : BUY, 90 + i % 13, i));
                bob.submit("SPY", order(i % 3 == 0 ? SELL : BUY, 90 + i % 11, i));
            }
            contents = contents(exchange);
        }
        execute(file, "ALTER TABLE symbol DROP COLUMN currency", "ALTER TABLE symbol DROP COLUMN currency_sign",
            "ALTER TABLE symbol DROP COLUMN last_price", "ALTER TABLE open_order DROP COLUMN can_take", "ALTER TABLE open_order DROP COLUMN can_make",
            "ALTER TABLE open_order DROP COLUMN min_fill", "ALTER TABLE open_order DROP COLUMN trigger_above", "ALTER TABLE open_order DROP COLUMN trigger_below",
            "PRAGMA user_version = 7");
        execute(historyOf("2026-03-01"), "ALTER TABLE \"order\" DROP COLUMN trigger_above", "ALTER TABLE \"order\" DROP COLUMN trigger_below",
            "ALTER TABLE order_change DROP COLUMN price");

        try (var exchange = open()) {
            assertEquals(contents, contents(exchange));
        }
        // The same day goes on
        try (var exchange = open(); var carol = exchange.connectTrader("carol")) {
            var waiting = new Order(BUY, 5, 1L, true, true, 0, null, new Trigger(1_000L, null));
            long id = carol.submit("SPY", waiting).orderId();
            carol.replace("SPY", id, null, 2L);
            assertEquals(waiting, exchange.history().order("carol", id).orElseThrow().order());
            assertEquals(2, exchange.history().order("carol", id).orElseThrow().price());
            // Fires at once: the last price is known
            carol.submit("SPY", new Order(BUY, 5, 1L, true, true, 0, null, new Trigger(1L, null)));
            assertEquals(1, books(exchange).get("SPY").stream().filter(o -> o.participant().equals("carol")).count());
        }
    }

    @Test
    void upgradesFromTheVersionWithoutCurrencies() throws Exception {
        try (var exchange = open(); var alice = exchange.connectTrader("alice")) {
            exchange.admin().createSymbol("SPY", 2);
            alice.submit("SPY", order(SELL, 100, 1));
        }
        execute(file, "ALTER TABLE symbol DROP COLUMN currency", "ALTER TABLE symbol DROP COLUMN currency_sign", "PRAGMA user_version = 8");

        for (int i = 0; i < 2; i++) {
            try (var exchange = open()) {
                assertEquals(List.of(new ExchangeEvent.SymbolCreated("SPY", 2, Currency.USD, false)), symbols(exchange));
                assertEquals(1, books(exchange).get("SPY").size());
            }
        }
    }

    @Test
    void upgradesFromTheVersionWithoutAnnouncements() throws Exception {
        try (var exchange = open()) {
            exchange.admin().setPaused(true);
        }
        execute(file, "ALTER TABLE exchange DROP COLUMN announcement", "PRAGMA user_version = 10");
        execute(file, "UPDATE exchange SET paused = 1");

        try (var exchange = open()) {
            exchange.admin().setAnnouncement("Closed tomorrow");
        }
        try (var exchange = open()) {
            var events = new ArrayList<ExchangeEvent>();
            exchange.subscribe(events::add);
            assertEquals(List.of(new ExchangeEvent.ExchangeStatus(true, "Closed tomorrow")), events);
        }
    }

    @Test
    void upgradesFromTheVersionThatCouldNotPauseTheExchange() throws Exception {
        try (var exchange = open(); var alice = exchange.connectTrader("alice")) {
            exchange.admin().createSymbol("SPY", 2, new Currency("EUR", "€"));
            alice.submit("SPY", order(SELL, 100, 1));
        }
        execute(file, "DROP TABLE exchange", "PRAGMA user_version = 9");

        try (var exchange = open()) {
            assertEquals(List.of(new ExchangeEvent.SymbolCreated("SPY", 2, new Currency("EUR", "€"), false)), symbols(exchange));
            exchange.admin().setPaused(true);
        }
        try (var exchange = open(); var alice = exchange.connectTrader("alice")) {
            assertEquals(1, books(exchange).get("SPY").size());
            assertEquals(RejectReason.EXCHANGE_PAUSED, alice.submit("SPY", order(BUY, 1, 1)).rejection());
        }
    }

    @Test
    void ordersExpireAfterReopening() {
        var expiresAt = now.plusSeconds(60);
        try (var exchange = open(); var alice = exchange.connectTrader("alice")) {
            exchange.admin().createSymbol("SPY");
            alice.submit("SPY", new Order(SELL, 5, 100L, true, true, 0, expiresAt, null));
        }
        now = expiresAt;
        try (var exchange = open(); var bob = exchange.connectTrader("bob")) {
            assertEquals(0, bob.submit("SPY", order(BUY, 100, 5)).filled());
            var canceled = exchange.history().events("alice", 1).getFirst();
            assertEquals(new TraderEvent.Canceled("SPY", 0, 5, CancelReason.EXPIRED), canceled.event());
            assertEquals(expiresAt, canceled.time());
        }
    }

    @Test
    void refusesTheHistoryOfAnother() throws IOException {
        try (var exchange = open(); var alice = exchange.connectTrader("alice")) {
            exchange.admin().createSymbol("SPY");
            alice.submit("SPY", order(SELL, 100, 1));
        }
        Files.delete(file);

        var error = assertThrows(IllegalStateException.class, this::open);
        assertTrue(error.getMessage().contains(dir.resolve("history").toString()), error.getMessage());
        assertThrows(IllegalStateException.class, this::open);
    }

    // version-6.db was written by that version, with events of two days
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6})
    void upgradesFromEveryVersion(int version) throws Exception {
        try (var old = getClass().getResourceAsStream("/version-6.db")) {
            Files.copy(old, file);
        }
        if (version <= 5) execute(file, "ALTER TABLE symbol DROP COLUMN paused");
        if (version <= 4) execute(file, "ALTER TABLE symbol DROP COLUMN decimals");
        if (version <= 3) execute(file, "DROP TABLE position");
        if (version <= 2) execute(file, "DROP TABLE candle");
        if (version == 1) execute(file, "DROP TABLE symbol", "DROP TABLE open_order", "DROP TABLE next_id", "UPDATE event SET reason = NULL WHERE type = 'Canceled'");
        execute(file, "PRAGMA user_version = " + version);
        // As if it had not ended the first time
        Files.createDirectory(dir.resolve("history.upgrading"));
        Files.writeString(dir.resolve("history.upgrading").resolve("2026-12-23.db"), "half");

        now = Instant.parse("2026-12-24T23:00:00Z");
        List<Object> contents;
        try (var exchange = open()) {
            assertEquals(List.of(
                new ExchangeEvent.SymbolCreated("SPY", version > 4 ? 2 : 0, Currency.USD, false),
                new ExchangeEvent.SymbolCreated("QQQ", 0, Currency.USD, false),
                new ExchangeEvent.SymbolCreated("IWM", version > 4 ? 4 : 0, Currency.USD, version > 5)), symbols(exchange));
            assertEquals(47, books(exchange).values().stream().mapToInt(List::size).sum());
            assertEquals(List.of(new Position("IWM", -54), new Position("QQQ", -4), new Position("SPY", 35)), exchange.history().positions("alice"));
            assertEquals(List.of(new Position("IWM", 68), new Position("QQQ", 19), new Position("SPY", -63)), exchange.history().positions("bob"));
            assertEquals(List.of(new Position("IWM", -14), new Position("QQQ", -15), new Position("SPY", 28)), exchange.history().positions("carol"));

            var trades = SYMBOLS.stream().flatMap(s -> exchange.history().trades("alice", s, 1_000).stream()).toList();
            assertEquals(136, trades.size());
            var candles = SYMBOLS.stream().flatMap(s -> exchange.history().candles(s, Duration.ofMinutes(5), Instant.EPOCH).stream()).toList();
            assertEquals(136, candles.stream().mapToLong(Candle::trades).sum());
            assertEquals(trades.stream().mapToLong(t -> t.fill().price() * t.fill().qty()).sum(), candles.stream().mapToLong(Candle::turnover).sum());
            contents = contents(exchange);
        }
        assertEquals(11, query(file, "PRAGMA user_version"));
        assertEquals(List.of("2026-12-23.db", "2026-12-24.db"), historyFiles());
        assertFalse(Files.exists(dir.resolve("history.upgrading")));
        assertEquals(contents, contentsAfterReopening());

        try (var exchange = open(); var alice = exchange.connectTrader("alice"); var dave = exchange.connectTrader("dave")) {
            assertEquals(250, alice.submit("SPY", order(SELL, 1, 1)).orderId());
            dave.submit("QQQ", new Order(BUY, 1, null, true, false, 1, null, null));
            assertTrue(exchange.history().trade("dave", 136).isPresent());
        }
    }

    @Test
    void refusesANewerVersion() throws SQLException {
        Exchange.open(file).close();
        execute(file, "PRAGMA user_version = 99");

        assertThrows(IllegalStateException.class, () -> Exchange.open(file));
    }

    // A container and its host do not see each other's file locks
    @Test
    void isNotOpenedWhileAnotherSystemHoldsIt() throws IOException {
        var lock = dir.resolve("test.db.lock");
        Files.writeString(lock, "Other OS");

        var error = assertThrows(IllegalStateException.class, () -> Exchange.open(file));

        assertTrue(error.getMessage().contains("on Other OS"), error.getMessage());
        assertFalse(Files.exists(file));
        assertEquals("Other OS", Files.readString(lock));
    }

    @Test
    void tellsOtherSystemsWhileItIsOpen() throws IOException {
        var lock = dir.resolve("test.db.lock");
        try (var exchange = Exchange.open(file)) {
            assertEquals(System.getProperty("os.name"), Files.readString(lock));
            assertThrows(IllegalStateException.class, () -> Exchange.open(file));
            assertEquals(System.getProperty("os.name"), Files.readString(lock));
        }
        assertEquals("", Files.readString(lock));
    }

    @Test
    void opensAfterACrashInTheSameSystem() throws IOException {
        Files.writeString(dir.resolve("test.db.lock"), System.getProperty("os.name"));

        Exchange.open(file).close();
    }
}
