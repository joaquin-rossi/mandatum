package mandatum.internal;

import static mandatum.Side.BUY;
import static mandatum.Side.SELL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import mandatum.CancelReason;
import mandatum.Candle;
import mandatum.Exchange;
import mandatum.ExchangeEvent;
import mandatum.Order;
import mandatum.OrderDetails;
import mandatum.OrderDetails.Status;
import mandatum.Position;
import mandatum.PriceQty;
import mandatum.RejectReason;
import mandatum.Side;
import mandatum.TraderConnection;
import mandatum.TraderEvent;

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

    private static Map<String, List<BookEvent.Rested>> books(Exchange exchange) {
        var books = new HashMap<String, List<BookEvent.Rested>>();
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
            switch (random.nextInt(10)) {
                case 0, 1 -> trader.cancel(symbol, id);
                case 2, 3 -> trader.reduce(symbol, id, random.nextInt(10));
                default -> lastId = trader.submit(symbol, order(random.nextBoolean() ? BUY : SELL, 95 + random.nextInt(10), 1 + random.nextInt(20))).orderId();
            }
        }
        connections.forEach(TraderConnection::close);
    }

    @Test
    void everythingIsTheSameAfterReopening() {
        Map<String, List<BookEvent.Rested>> books;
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
        exchange.subscribe(symbols::add);
        return symbols;
    }

    @Test
    void symbolsKeepTheirDecimals() {
        try (var exchange = Exchange.open(file)) {
            exchange.admin().createSymbol("SPY", 2);
            exchange.admin().createSymbol("QQQ");
            exchange.admin().setDecimals("QQQ", 4);
        }
        try (var exchange = Exchange.open(file)) {
            assertEquals(List.of(new ExchangeEvent.SymbolCreated("SPY", 2, false), new ExchangeEvent.SymbolCreated("QQQ", 4, false)), symbols(exchange));
        }
    }

    @Test
    void aPausedSymbolStaysPaused() {
        try (var exchange = Exchange.open(file)) {
            List.of("SPY", "QQQ").forEach(exchange.admin()::createSymbol);
            exchange.admin().setPaused("QQQ", true);
        }
        try (var exchange = Exchange.open(file); var alice = exchange.connectTrader("alice")) {
            assertEquals(List.of(new ExchangeEvent.SymbolCreated("SPY", 0, false), new ExchangeEvent.SymbolCreated("QQQ", 0, true)), symbols(exchange));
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
        Map<String, List<BookEvent.Rested>> books;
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
                assertThrows(IllegalStateException.class, () -> bob.submit("SPY", order(BUY, 100, 1)));
                assertThrows(IllegalStateException.class, () -> bob.submit("SPY", order(BUY, 100, 1)));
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
            operate(exchange, 200, 1);
            try (var dave = exchange.connectTrader("dave")) {
                id = dave.submit("SPY", order(BUY, 1, 3)).orderId();
            }
            now = now.plusNanos(1_000);
            operate(exchange, 200, 2);
            // Nothing on the next day, and then an hour back
            now = now.plus(Duration.ofDays(2));
            operate(exchange, 200, 3);
            now = now.minus(Duration.ofHours(1));
            operate(exchange, 200, 4);
            try (var dave = exchange.connectTrader("dave")) {
                dave.cancel("SPY", id);
            }

            assertTrue(historyFiles().containsAll(List.of("2026-03-01.db", "2026-03-02.db", "2026-03-04.db")));
            assertEquals(List.of(new TraderEvent.Canceled("SPY", id, 3, CancelReason.REQUESTED), new TraderEvent.Submitted("SPY", id, order(BUY, 1, 3))),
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
            alice.submit("SPY", new Order(SELL, 2, 200L, true, true, 0, now.plusSeconds(60)));
            alice.submit("SPY", new Order(SELL, 2, 200L, false, true, 0, now.plusSeconds(3_600)));
            bob.submit("SPY", new Order(BUY, 1_000, 150L, true, false, 1, null));
            contents = contents(exchange);
        }
        Files.move(older, file, StandardCopyOption.REPLACE_EXISTING);

        assertEquals(contents, contentsAfterReopening());
        assertEquals(contents, contentsAfterReopening());
    }

    @Test
    void ordersExpireAfterReopening() {
        var expiresAt = now.plusSeconds(60);
        try (var exchange = open(); var alice = exchange.connectTrader("alice")) {
            exchange.admin().createSymbol("SPY");
            alice.submit("SPY", new Order(SELL, 5, 100L, true, true, 0, expiresAt));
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
                new ExchangeEvent.SymbolCreated("SPY", version > 4 ? 2 : 0, false),
                new ExchangeEvent.SymbolCreated("QQQ", 0, false),
                new ExchangeEvent.SymbolCreated("IWM", version > 4 ? 4 : 0, version > 5)), symbols(exchange));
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
        assertEquals(7, query(file, "PRAGMA user_version"));
        assertEquals(List.of("2026-12-23.db", "2026-12-24.db"), historyFiles());
        assertFalse(Files.exists(dir.resolve("history.upgrading")));
        assertEquals(contents, contentsAfterReopening());

        try (var exchange = open(); var alice = exchange.connectTrader("alice"); var dave = exchange.connectTrader("dave")) {
            assertEquals(250, alice.submit("SPY", order(SELL, 1, 1)).orderId());
            dave.submit("QQQ", new Order(BUY, 1, null, true, false, 1, null));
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
