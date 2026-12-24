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
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mandatum.CancelReason;
import mandatum.Candle;
import mandatum.Exchange;
import mandatum.ExchangeEvent;
import mandatum.Order;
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

    @BeforeEach
    void setUp() {
        file = dir.resolve("test.db");
    }

    private static Order order(Side side, long price, long qty) {
        return new Order(side, new PriceQty(price, qty));
    }

    private long query(String sql) throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             var statement = connection.createStatement();
             var row = statement.executeQuery(sql)) {
            return row.next() ? row.getLong(1) : -1;
        }
    }

    private void execute(String... statements) throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file); var statement = connection.createStatement()) {
            for (var sql : statements) statement.execute(sql);
        }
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
    void upgradingAddsTheTurnoverToTheCandles() throws SQLException {
        List<Candle> candles;
        try (var exchange = Exchange.open(file)) {
            SYMBOLS.forEach(exchange.admin()::createSymbol);
            operate(exchange, 300, 7);
            candles = exchange.history().candles("SPY", Duration.ofMinutes(5), Instant.EPOCH);
        }
        assertFalse(candles.isEmpty());
        execute("ALTER TABLE candle DROP COLUMN turnover", "ALTER TABLE symbol DROP COLUMN paused", "PRAGMA user_version = 5");

        for (int i = 0; i < 2; i++) {
            try (var exchange = Exchange.open(file)) {
                assertEquals(candles, exchange.history().candles("SPY", Duration.ofMinutes(5), Instant.EPOCH));
            }
        }
    }

    @Test
    void upgradingLeavesTheSymbolsWithoutDecimals() throws SQLException {
        try (var exchange = Exchange.open(file)) {
            exchange.admin().createSymbol("SPY", 2);
        }
        execute("ALTER TABLE symbol DROP COLUMN decimals", "ALTER TABLE symbol DROP COLUMN paused", "PRAGMA user_version = 4");

        try (var exchange = Exchange.open(file)) {
            assertEquals(List.of(new ExchangeEvent.SymbolCreated("SPY", 0, false)), symbols(exchange));
            exchange.admin().setDecimals("SPY", 2);
        }
        try (var exchange = Exchange.open(file)) {
            assertEquals(List.of(new ExchangeEvent.SymbolCreated("SPY", 2, false)), symbols(exchange));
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
    void openingDoesNotReadTheEvents() throws SQLException {
        try (var exchange = Exchange.open(file)) {
            SYMBOLS.forEach(exchange.admin()::createSymbol);
            operate(exchange, 100, 3);
        }
        execute("UPDATE event SET type = 'Unreadable', time = ''");

        try (var exchange = Exchange.open(file)) {
            assertFalse(books(exchange).get("SPY").isEmpty());
        }
    }

    @Test
    void operationsAreOnDiskBeforeAnyoneIsTold() throws Exception {
        try (var exchange = Exchange.open(file); var alice = exchange.connectTrader("alice")) {
            exchange.admin().createSymbol("SPY");
            var whenNotified = new ArrayList<Long>();
            alice.subscribe(e -> {
                try {
                    whenNotified.add(query("SELECT count(*) FROM event WHERE type = 'Submitted'"));
                } catch (SQLException ex) {
                    throw new IllegalStateException(ex);
                }
            });
            alice.submit("SPY", order(SELL, 100, 1));

            assertEquals(List.of(1L), whenNotified);
            assertEquals(1, query("SELECT count(*) FROM open_order"));
        }
    }

    @Test
    void aFailedWriteStopsTheExchange() throws SQLException {
        try (var exchange = Exchange.open(file); var alice = exchange.connectTrader("alice")) {
            exchange.admin().createSymbol("SPY");
            var events = new ArrayList<TraderEvent>();
            alice.subscribe(events::add);
            execute("DROP TABLE open_order");

            assertThrows(IllegalStateException.class, () -> alice.submit("SPY", order(SELL, 100, 1)));
            assertThrows(IllegalStateException.class, () -> alice.submit("SPY", order(SELL, 100, 1)));
            assertEquals(List.of(), events);
        }
        // The whole operation was undone
        assertEquals(0, query("SELECT count(*) FROM event WHERE type = 'Submitted'"));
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
        assertEquals(0, query("SELECT count(*) FROM event WHERE type = 'Matched' AND participant = book_participant"));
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
    void upgradesTheFirstVersion() throws SQLException {
        Map<String, List<BookEvent.Rested>> books;
        try (var exchange = Exchange.open(file)) {
            SYMBOLS.forEach(exchange.admin()::createSymbol);
            operate(exchange, 300, 4);
            books = books(exchange);
        }
        // What the first version wrote: only the events, without the reason of the cancels
        long lastOrderId = query("SELECT max(order_id) FROM event WHERE type = 'Submitted'");
        execute("DROP TABLE symbol", "DROP TABLE open_order", "DROP TABLE next_id", "DROP TABLE candle", "DROP TABLE position",
            "UPDATE event SET reason = NULL WHERE type = 'Canceled'", "PRAGMA user_version = 1");

        try (var exchange = Exchange.open(file); var alice = exchange.connectTrader("alice")) {
            assertEquals(books, books(exchange));
            assertTrue(exchange.history().events("alice", 1_000).stream()
                .anyMatch(c -> c.event() instanceof TraderEvent.Canceled e && e.reason() == CancelReason.REQUESTED));
            assertEquals(lastOrderId + 1, alice.submit("SPY", order(SELL, 100, 1)).orderId());
        }
        assertEquals(6, query("PRAGMA user_version"));
    }

    @Test
    void upgradingBuildsTheCandles() throws SQLException {
        var interval = Duration.ofMinutes(5);
        List<Candle> candles;
        try (var exchange = Exchange.open(file)) {
            SYMBOLS.forEach(exchange.admin()::createSymbol);
            operate(exchange, 300, 5);
            candles = exchange.history().candles("SPY", interval, Instant.EPOCH);
        }
        assertFalse(candles.isEmpty());
        execute("DROP TABLE candle", "DROP TABLE position", "ALTER TABLE symbol DROP COLUMN decimals",
            "ALTER TABLE symbol DROP COLUMN paused", "PRAGMA user_version = 2");

        // Once: the second time they are not added again
        for (int i = 0; i < 2; i++) {
            try (var exchange = Exchange.open(file)) {
                assertEquals(candles, exchange.history().candles("SPY", interval, Instant.EPOCH));
            }
        }
    }

    @Test
    void upgradingBuildsThePositions() throws SQLException {
        var positions = new HashMap<String, List<Position>>();
        try (var exchange = Exchange.open(file)) {
            SYMBOLS.forEach(exchange.admin()::createSymbol);
            operate(exchange, 300, 6);
            for (var name : TRADERS) positions.put(name, exchange.history().positions(name));
        }
        assertFalse(positions.get("alice").isEmpty());
        execute("DROP TABLE position", "ALTER TABLE symbol DROP COLUMN decimals", "ALTER TABLE symbol DROP COLUMN paused",
            "PRAGMA user_version = 3");

        // Once: the second time they are not added again
        for (int i = 0; i < 2; i++) {
            try (var exchange = Exchange.open(file)) {
                for (var name : TRADERS) assertEquals(positions.get(name), exchange.history().positions(name));
            }
        }
    }

    @Test
    void refusesANewerVersion() throws SQLException {
        Exchange.open(file).close();
        execute("PRAGMA user_version = 99");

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
