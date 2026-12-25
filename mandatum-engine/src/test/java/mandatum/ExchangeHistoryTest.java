package mandatum;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mandatum.OrderDetails.Status;

import static mandatum.Side.BUY;
import static mandatum.Side.SELL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The same behavior whether it is kept in memory or looked up in the database
abstract class ExchangeHistoryTest {
    static class InMemoryTest extends ExchangeHistoryTest {
        @Override
        Exchange open() {
            return Exchange.create();
        }
    }

    static class InDatabaseTest extends ExchangeHistoryTest {
        @TempDir
        Path dir;

        @Override
        Exchange open() {
            return Exchange.open(dir.resolve("test.db"));
        }
    }

    private Exchange exchange;
    private ExchangeHistory history;
    private TraderConnection alice;
    private TraderConnection bob;

    abstract Exchange open();

    @BeforeEach
    void setUp() {
        exchange = open();
        history = exchange.history();
        exchange.admin().createSymbol("SPY");
        exchange.admin().createSymbol("QQQ");
        alice = exchange.connectTrader("alice");
        bob = exchange.connectTrader("bob");
    }

    @AfterEach
    void tearDown() {
        exchange.close();
    }

    private static Order order(Side side, long price, long qty) {
        return new Order(side, new PriceQty(price, qty));
    }

    private static List<TraderEvent> events(List<OrderDetails.Change> changes) {
        return changes.stream().map(OrderDetails.Change::event).toList();
    }

    @Test
    void anOrderKeepsEverythingThatHappenedToIt() {
        long id = alice.submit("SPY", order(SELL, 100, 10)).orderId();
        bob.submit("SPY", order(BUY, 100, 3));
        alice.reduce("SPY", id, 5);
        alice.reduce("SPY", id, 99);
        alice.cancel("SPY", id);

        var details = history.order("alice", id).orElseThrow();
        assertEquals(Status.CANCELED, details.status());
        assertEquals(3, details.filled());
        assertEquals(0, details.remaining());
        assertEquals(List.of(
            new TraderEvent.Submitted("SPY", id, order(SELL, 100, 10)),
            new TraderEvent.Filled("SPY", id, 0, new PriceQty(100, 3), 7),
            new TraderEvent.Reduced("SPY", id, 5),
            new TraderEvent.ReduceRejected("SPY", id, 99, RejectReason.INVALID_QTY),
            new TraderEvent.Canceled("SPY", id, 5, CancelReason.REQUESTED)), events(details.changes()));
    }

    @Test
    void orderStatuses() {
        long open = alice.submit("SPY", order(SELL, 100, 10)).orderId();
        long filled = bob.submit("SPY", order(BUY, 100, 3)).orderId();
        long rejected = bob.submit("XXX", order(BUY, 100, 3)).orderId();

        assertEquals(Status.OPEN, history.order("alice", open).orElseThrow().status());
        assertEquals(7, history.order("alice", open).orElseThrow().remaining());
        assertEquals(Status.FILLED, history.order("bob", filled).orElseThrow().status());
        assertEquals(Status.REJECTED, history.order("bob", rejected).orElseThrow().status());
    }

    @Test
    void anOrderKeepsHowItWasSent() {
        var order = new Order(BUY, 5, 99L, true, true, 2, Instant.parse("2999-01-01T10:00:00.123456Z"), null);
        var atAnyPrice = new Order(BUY, 9, null, true, false, 0, null, null);
        long rejected = bob.submit("SPY", order).orderId();
        alice.submit("SPY", order(SELL, 99, 3));
        long open = bob.submit("SPY", order).orderId();
        alice.submit("SPY", order(SELL, 105, 4));
        long left = bob.submit("SPY", atAnyPrice).orderId();

        assertEquals(List.of(new TraderEvent.Rejected("SPY", rejected, order, RejectReason.MIN_FILL)), events(history.order("bob", rejected).orElseThrow().changes()));
        assertEquals(order, history.order("bob", open).orElseThrow().order());
        assertEquals(List.of(new TraderEvent.Open("SPY", open, new Order(BUY, 2, 99L, true, true, 0, order.expiresAt(), null))), history.openOrders("bob"));
        assertEquals(List.of(
            new TraderEvent.Submitted("SPY", left, atAnyPrice),
            new TraderEvent.Filled("SPY", left, 1, new PriceQty(105, 4), 5),
            new TraderEvent.Canceled("SPY", left, 5, CancelReason.CANNOT_MAKE)), events(history.order("bob", left).orElseThrow().changes()));
    }

    @Test
    void openOrdersOfEverySymbolOldestFirst() {
        long first = alice.submit("SPY", order(SELL, 100, 10)).orderId();
        long second = alice.submit("QQQ", order(BUY, 50, 1)).orderId();
        long canceled = alice.submit("QQQ", order(BUY, 49, 1)).orderId();
        alice.cancel("QQQ", canceled);
        alice.submit("XXX", order(BUY, 1, 1));
        bob.submit("SPY", order(BUY, 100, 3));

        assertEquals(List.of(
            new TraderEvent.Open("SPY", first, order(SELL, 100, 7)),
            new TraderEvent.Open("QQQ", second, order(BUY, 50, 1))), history.openOrders("alice"));
        assertEquals(List.of(), history.openOrders("bob"));
    }

    @Test
    void positionsAreWhatWasBoughtMinusWhatWasSold() {
        alice.submit("SPY", order(SELL, 100, 10));
        bob.submit("SPY", order(BUY, 100, 4));
        bob.submit("SPY", order(BUY, 99, 5));
        alice.submit("SPY", order(SELL, 99, 1));
        alice.submit("QQQ", order(BUY, 50, 3));
        bob.submit("QQQ", order(SELL, 50, 3));

        assertEquals(List.of(new Position("QQQ", 3), new Position("SPY", -5)), history.positions("alice"));
        assertEquals(List.of(new Position("QQQ", -3), new Position("SPY", 5)), history.positions("bob"));

        alice.submit("QQQ", order(SELL, 50, 3));
        bob.submit("QQQ", order(BUY, 50, 3));
        assertEquals(List.of(new Position("SPY", -5)), history.positions("alice"));
        assertEquals(List.of(), history.positions("carol"));
    }

    @Test
    void anOrderIsOnlyForItsOwner() {
        long id = alice.submit("SPY", order(SELL, 100, 10)).orderId();
        bob.cancel("SPY", id);
        alice.cancel("QQQ", id);

        assertEquals(Optional.empty(), history.order("bob", id));
        assertEquals(Optional.empty(), history.order("alice", 999));
        assertEquals(1, history.order("alice", id).orElseThrow().changes().size());
    }

    @Test
    void aTradeShowsOnlyTheOwnOrders() {
        long sell = alice.submit("SPY", order(SELL, 100, 10)).orderId();
        long buy = bob.submit("SPY", order(BUY, 100, 3)).orderId();

        var trade = history.trade("alice", 0).orElseThrow();
        assertEquals(new PriceQty(100, 3), trade.fill());
        assertEquals(BUY, trade.takerSide());
        assertEquals(List.of(sell), trade.orderIds());
        assertEquals(List.of(buy), history.trade("bob", 0).orElseThrow().orderIds());
        assertEquals(List.of(), history.trade("carol", 0).orElseThrow().orderIds());
        assertEquals(Optional.empty(), history.trade("alice", 1));
    }

    @Test
    void tradesOfASymbolNewestFirst() {
        for (int i = 1; i <= 3; i++) {
            alice.submit("SPY", order(SELL, 100, i));
            bob.submit("SPY", order(BUY, 100, i));
        }
        alice.submit("QQQ", order(SELL, 50, 9));
        bob.submit("QQQ", order(BUY, 50, 9));

        assertEquals(List.of(2L, 1L), history.trades("alice", "SPY", 2).stream().map(TradeDetails::tradeId).toList());
        assertEquals(List.of(3L), history.trades("alice", "QQQ", 20).stream().map(TradeDetails::tradeId).toList());
        assertEquals(List.of(), history.trades("alice", "XXX", 20));
    }

    @Test
    void candlesSummarizeTheTradesOfASymbol() {
        for (long price : List.of(100, 103, 98, 101)) {
            alice.submit("SPY", order(SELL, price, 2));
            bob.submit("SPY", order(BUY, price, 2));
        }
        alice.submit("QQQ", order(SELL, 50, 9));
        bob.submit("QQQ", order(BUY, 50, 9));

        // Long enough for all of them to be in the same one
        var interval = Duration.ofDays(36_500);
        var start = Instant.EPOCH;
        assertEquals(List.of(new Candle(start, 100, 103, 98, 101, 8, 804, 4, 3)), history.candles("SPY", interval, Instant.now()));
        assertEquals(List.of(new Candle(start, 50, 50, 50, 50, 9, 450, 1, 4)), history.candles("QQQ", interval, Instant.now()));
        assertEquals(List.of(), history.candles("XXX", interval, Instant.now()));
        assertEquals(List.of(), history.candles("SPY", Duration.ofMinutes(1), Instant.now().plusSeconds(120)));
        // Not whole minutes
        assertEquals(history.candles("SPY", interval, Instant.now()), history.candles("SPY", interval.plusSeconds(1), Instant.now()));
        assertEquals(8, history.candles("SPY", Duration.ofSeconds(1), Instant.now().minusSeconds(60)).stream().mapToLong(Candle::qty).sum());
        assertEquals(List.of(), history.candles("SPY", Duration.ofSeconds(5), Instant.now().plusSeconds(120)));
    }

    @Test
    void ownEventsOfEverySymbolNewestFirst() {
        long first = alice.submit("SPY", order(SELL, 100, 1)).orderId();
        long second = alice.submit("QQQ", order(SELL, 50, 1)).orderId();
        long buy = bob.submit("SPY", order(BUY, 100, 1)).orderId();
        long newer = alice.submit("QQQ", order(BUY, 50, 2)).orderId();

        var all = List.of(
            new TraderEvent.Canceled("QQQ", second, 1, CancelReason.SELF_TRADE),
            new TraderEvent.Submitted("QQQ", newer, order(BUY, 50, 2)),
            new TraderEvent.Filled("SPY", first, 0, new PriceQty(100, 1), 0),
            new TraderEvent.Submitted("QQQ", second, order(SELL, 50, 1)),
            new TraderEvent.Submitted("SPY", first, order(SELL, 100, 1)));
        assertEquals(all, events(history.events("alice", 50)));
        var newest = history.events("alice", 3);
        assertEquals(all.subList(0, 3), events(newest));
        var older = history.events("alice", newest.getLast().id(), 3);
        assertEquals(all.subList(3, 5), events(older));
        var ofQqq = history.events("alice", EventFilter.in("QQQ"), Long.MAX_VALUE, 2);
        assertEquals(all.subList(0, 2), events(ofQqq));
        assertEquals(List.of(all.get(3)), events(history.events("alice", EventFilter.in("QQQ"), ofQqq.getLast().id(), 2)));
        assertEquals(List.of(), history.events("alice", older.getLast().id(), 3));
        assertEquals(List.of(
            new TraderEvent.Filled("SPY", buy, 0, new PriceQty(100, 1), 0),
            new TraderEvent.Submitted("SPY", buy, order(BUY, 100, 1))), events(history.events("bob", 50)));
    }

    @Test
    void anEventIsInTheHistoryWhenItIsNotified() throws Exception {
        var found = new LinkedBlockingQueue<Boolean>();
        alice.subscribe(e -> found.add(history.order("alice", e.orderId()).isPresent()));
        alice.submit("SPY", order(SELL, 100, 1));

        assertTrue(found.poll(5, TimeUnit.SECONDS));
    }

    @Test
    void anOrderWithATriggerWaitsForIt() {
        var stop = new Order(SELL, 5, null, true, false, 0, null, new Trigger(null, 98L));
        long id = alice.submit("SPY", stop).orderId();
        assertEquals(Status.WAITING, history.order("alice", id).orElseThrow().status());
        assertEquals(List.of(new TraderEvent.Open("SPY", id, stop)), history.openOrders("alice"));

        bob.submit("SPY", order(BUY, 97, 3));
        bob.submit("SPY", order(BUY, 98, 1));
        alice.submit("SPY", order(SELL, 98, 1));

        var details = history.order("alice", id).orElseThrow();
        assertEquals(List.of(
            new TraderEvent.Submitted("SPY", id, stop),
            new TraderEvent.Triggered("SPY", id),
            new TraderEvent.Filled("SPY", id, 1, new PriceQty(97, 3), 2),
            new TraderEvent.Canceled("SPY", id, 2, CancelReason.CANNOT_MAKE)), events(details.changes()));
        assertEquals(Status.CANCELED, details.status());
        assertEquals(List.of(), history.openOrders("alice"));
    }

    @Test
    void aReplacedOrderKeepsItsIdAndHistory() {
        long id = alice.submit("SPY", order(SELL, 100, 10)).orderId();
        bob.submit("SPY", order(BUY, 100, 3));
        bob.submit("SPY", order(BUY, 99, 2));

        assertEquals(new SubmitResult(id, null, 2, List.of()), alice.replace("SPY", id, 9L, 99L));
        alice.replace("SPY", id, 0L, null);

        var details = history.order("alice", id).orElseThrow();
        assertEquals(order(SELL, 100, 10), details.order());
        assertEquals(List.of(5L, 7L, 99L), List.of(details.filled(), details.remaining(), details.price()));
        assertEquals(List.of(
            new TraderEvent.Replaced("SPY", id, 9, 99L),
            new TraderEvent.Filled("SPY", id, 1, new PriceQty(99, 2), 7),
            new TraderEvent.ReplaceRejected("SPY", id, 0L, null, RejectReason.INVALID_QTY)), events(details.changes()).subList(2, 5));
        assertEquals(List.of(new TraderEvent.Open("SPY", id, order(SELL, 99, 7))), history.openOrders("alice"));
    }

    @Test
    void theTradesOfADayHaveBothParticipants() {
        long sell = alice.submit("SPY", order(SELL, 100, 10)).orderId();
        long buy = bob.submit("SPY", order(BUY, 100, 3)).orderId();
        bob.submit("QQQ", order(BUY, 50, 1));
        alice.submit("QQQ", order(SELL, 50, 1));

        var trades = new ArrayList<TradeReport>();
        var today = LocalDate.ofInstant(history.trade("alice", 0).orElseThrow().time(), ZoneOffset.UTC);
        history.trades(today, trades::add);
        history.trades(today.minusDays(1), trades::add);

        assertEquals(List.of("SPY", "QQQ"), trades.stream().map(TradeReport::symbol).toList());
        assertEquals(new TradeReport(0, history.trade("alice", 0).orElseThrow().time(), "SPY", new PriceQty(100, 3), BUY, "bob", buy, "alice", sell), trades.getFirst());
        assertEquals("bob", trades.getLast().buyer());
        assertEquals(SELL, trades.getLast().takerSide());
    }

    @Test
    void ownEventsByType() {
        long id = alice.submit("SPY", order(SELL, 100, 10)).orderId();
        bob.submit("SPY", order(BUY, 100, 3));
        alice.reduce("SPY", id, 99);
        alice.reduce("SPY", id, 5);
        alice.submit("XXX", order(SELL, 100, 1));
        alice.submit("QQQ", order(SELL, 100, 1));
        alice.cancel("QQQ", id);
        alice.cancel("SPY", id);

        assertEquals(List.of("Filled"), types(null, TraderEvent.Filled.class));
        assertEquals(List.of("Submitted", "Submitted"), types(null, TraderEvent.Submitted.class));
        assertEquals(List.of("CancelRejected", "Rejected", "ReduceRejected"),
            types(null, TraderEvent.Rejected.class, TraderEvent.CancelRejected.class, TraderEvent.ReduceRejected.class, TraderEvent.ReplaceRejected.class));
        assertEquals(List.of("ReduceRejected"), types("SPY", TraderEvent.Rejected.class, TraderEvent.ReduceRejected.class));
        assertEquals(List.of("Canceled", "Reduced"), types("SPY", TraderEvent.Canceled.class, TraderEvent.Reduced.class));
    }

    @SafeVarargs
    private List<String> types(String symbol, Class<? extends TraderEvent>... types) {
        return history.events("alice", new EventFilter(symbol, Set.of(types)), Long.MAX_VALUE, 50).stream().map(c -> c.event().getClass().getSimpleName()).toList();
    }

    @Test
    void anOrderHasItsParticipant() {
        long id = alice.submit("SPY", order(SELL, 100, 10)).orderId();
        long rejected = bob.submit("XXX", order(SELL, 100, 10)).orderId();
        assertEquals(Optional.of("alice"), history.participant(id));
        assertEquals(Optional.of("bob"), history.participant(rejected));
        assertEquals(Optional.empty(), history.participant(99));
    }

    @Test
    void theParticipantsOfASymbol() {
        alice.submit("SPY", order(SELL, 100, 10));
        alice.submit("SPY", order(SELL, 101, 2));
        bob.submit("SPY", order(BUY, 100, 4));
        bob.submit("SPY", order(BUY, 90, 7));
        exchange.connectTrader("carol").submit("SPY", order(BUY, 80, 1));
        exchange.connectTrader("dave").submit("QQQ", order(BUY, 80, 1));

        assertEquals(List.of(new SymbolParticipant("alice", 2, 0, 8, -4), new SymbolParticipant("bob", 1, 7, 0, 4), new SymbolParticipant("carol", 1, 1, 0, 0)),
            history.participants("SPY"));
        assertEquals(List.of(), history.participants("XXX"));
    }

    @Test
    void ownTrades() {
        long sell = alice.submit("SPY", order(SELL, 100, 10)).orderId();
        long buy = bob.submit("SPY", order(BUY, 100, 3)).orderId();
        exchange.connectTrader("carol").submit("SPY", order(BUY, 100, 1));
        bob.submit("QQQ", order(BUY, 50, 1));
        alice.submit("QQQ", order(SELL, 50, 1));
        var time = history.trade(0).orElseThrow().time();

        assertEquals(new TradeReport(0, time, "SPY", new PriceQty(100, 3), BUY, "bob", buy, "alice", sell), history.trade(0).orElseThrow());
        assertEquals(Optional.empty(), history.trade(9));
        var own = new OwnTrade(0, time, "SPY", buy, BUY, new PriceQty(100, 3), true);
        assertEquals(List.of(own), history.ownTrades("bob", "SPY", time, 10));
        assertEquals(List.of(), history.ownTrades("bob", "SPY", Instant.now().plusSeconds(9), 10));
        assertEquals(List.of(1L), history.ownTrades("alice", "SPY", time, 1).stream().map(OwnTrade::tradeId).toList());

        var ofTheDay = new ArrayList<OwnTrade>();
        history.ownTrades("bob", LocalDate.ofInstant(time, ZoneOffset.UTC), ofTheDay::add);
        history.ownTrades("bob", LocalDate.ofInstant(time, ZoneOffset.UTC).minusDays(1), ofTheDay::add);
        assertEquals(List.of(0L, 2L), ofTheDay.stream().map(OwnTrade::tradeId).toList());
        assertEquals(own, ofTheDay.getFirst());
        assertEquals(BUY, ofTheDay.getLast().side());
        assertFalse(ofTheDay.getLast().taker());
    }
}
