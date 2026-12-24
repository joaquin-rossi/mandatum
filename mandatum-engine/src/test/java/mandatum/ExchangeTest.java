package mandatum;

import static mandatum.Side.BUY;
import static mandatum.Side.SELL;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ExchangeTest {
    private final Exchange exchange = Exchange.create();
    private TraderConnection alice;
    private TraderConnection bob;

    @BeforeEach
    void setUp() {
        exchange.admin().createSymbol("SPY");
        alice = exchange.connectTrader("alice");
        bob = exchange.connectTrader("bob");
    }

    private static Order order(Side side, long price, long qty) {
        return new Order(side, new PriceQty(price, qty));
    }

    @Test
    void eachTraderGetsOnlyTheirEvents() {
        var toAlice = new ArrayList<TraderEvent>();
        var toBob = new ArrayList<TraderEvent>();
        alice.subscribe(toAlice::add);
        bob.subscribe(toBob::add);

        long sell = alice.submit("SPY", order(SELL, 100, 5)).orderId();
        long buy = bob.submit("SPY", order(BUY, 100, 2)).orderId();

        assertEquals(List.of(
            new TraderEvent.Submitted("SPY", sell, order(SELL, 100, 5)),
            new TraderEvent.Filled("SPY", sell, 0, new PriceQty(100, 2), 3)), toAlice);
        assertEquals(List.of(
            new TraderEvent.Submitted("SPY", buy, order(BUY, 100, 2)),
            new TraderEvent.Filled("SPY", buy, 0, new PriceQty(100, 2), 0)), toBob);
    }

    @Test
    void theTraderIsToldAboutASelfTrade() {
        long old = alice.submit("SPY", order(SELL, 100, 5)).orderId();
        var events = new ArrayList<TraderEvent>();
        var trades = new ArrayList<SymbolEvent>();
        alice.subscribe(events::add);
        events.clear();
        exchange.subscribeSymbol("SPY", SymbolEvent.Trade.class, trades::add);

        long id = alice.submit("SPY", order(BUY, 100, 5)).orderId();

        assertEquals(List.of(
            new TraderEvent.Submitted("SPY", id, order(BUY, 100, 5)),
            new TraderEvent.Canceled("SPY", old, 5, CancelReason.SELF_TRADE)), events);
        assertEquals(List.of(), trades);
    }

    @Test
    void unknownSymbolIsRejected() {
        var events = new ArrayList<TraderEvent>();
        alice.subscribe(events::add);

        long id = alice.submit("XXX", order(BUY, 1, 1)).orderId();
        assertFalse(alice.cancel("XXX", id));
        assertFalse(alice.reduce("XXX", id, 1));

        assertEquals(List.of(
            new TraderEvent.Rejected("XXX", id, order(BUY, 1, 1), RejectReason.UNKNOWN_SYMBOL),
            new TraderEvent.CancelRejected("XXX", id, RejectReason.UNKNOWN_SYMBOL),
            new TraderEvent.ReduceRejected("XXX", id, 1, RejectReason.UNKNOWN_SYMBOL)), events);
    }

    @Test
    void symbolsAreUnique() {
        assertEquals(List.of("SPY"), exchange.symbols());
        assertThrows(SymbolExistsException.class, () -> exchange.admin().createSymbol("SPY"));
        assertThrows(UnknownSymbolException.class, () -> exchange.subscribeSymbol("XXX", e -> {}));
    }

    @Test
    void subscribingLateSendsTheOpenOrdersOfEverySymbol() {
        exchange.admin().createSymbol("QQQ");
        long a = alice.submit("SPY", order(SELL, 100, 5)).orderId();
        long b = alice.submit("QQQ", order(BUY, 50, 1)).orderId();
        bob.submit("SPY", order(BUY, 100, 2));
        bob.submit("SPY", order(BUY, 90, 2));

        var events = new ArrayList<TraderEvent>();
        alice.subscribe(events::add);

        assertEquals(List.of(
            new TraderEvent.Open("SPY", a, order(SELL, 100, 3)),
            new TraderEvent.Open("QQQ", b, order(BUY, 50, 1))), events);
    }

    @Test
    void subscribingToASymbolSendsOnlyTheRequestedTypes() {
        alice.submit("SPY", order(BUY, 98, 5));
        var events = new ArrayList<SymbolEvent>();
        exchange.subscribeSymbol("SPY", Set.of(SymbolEvent.TopOfBook.class, SymbolEvent.LevelUpdated.class), events::add);

        assertEquals(List.of(
            new SymbolEvent.TopOfBook("SPY", new PriceQty(98, 5), null),
            new SymbolEvent.LevelUpdated("SPY", BUY, 98, 5)), events);
        events.clear();

        // Away from the best price: the level changes, the top does not
        alice.submit("SPY", order(BUY, 97, 1));
        assertEquals(List.of(new SymbolEvent.LevelUpdated("SPY", BUY, 97, 1)), events);
    }

    @Test
    void theMarketSeesExecutionsApartFromCancels() {
        long sell = alice.submit("SPY", order(SELL, 100, 5)).orderId();
        var events = new ArrayList<SymbolEvent>();
        exchange.subscribeSymbol("SPY", Set.of(SymbolEvent.OrderExecuted.class, SymbolEvent.OrderDeleted.class), events::add);

        bob.submit("SPY", order(BUY, 100, 2));
        alice.cancel("SPY", sell);

        assertEquals(List.of(
            new SymbolEvent.OrderExecuted("SPY", sell, 0, new PriceQty(100, 2), 3),
            new SymbolEvent.OrderDeleted("SPY", sell)), events);
    }

    @Test
    void aTradeIsNotifiedWithTheTimeItIsRecordedWith() {
        var trades = new ArrayList<SymbolEvent.Trade>();
        exchange.subscribeSymbol("SPY", SymbolEvent.Trade.class, trades::add);
        alice.submit("SPY", order(SELL, 100, 5));
        bob.submit("SPY", order(BUY, 100, 2));

        assertEquals(exchange.history().trade("alice", 0).orElseThrow().time(), trades.getFirst().time());
    }

    @Test
    void exchangeSubscriptionStartsWithTheExistingSymbols() {
        var events = new ArrayList<ExchangeEvent>();
        exchange.subscribe(events::add);
        exchange.admin().createSymbol("QQQ", 2);

        assertEquals(List.of(new ExchangeEvent.ExchangeStatus(false, null), new ExchangeEvent.SymbolCreated("SPY", 0, Currency.USD, false), new ExchangeEvent.SymbolCreated("QQQ", 2, Currency.USD, false)), events);
    }

    @Test
    void theDecimalsOfASymbolCanChange() {
        var events = new ArrayList<ExchangeEvent>();
        exchange.subscribe(events::add);
        exchange.admin().setDecimals("SPY", 2);
        assertEquals(List.of(new ExchangeEvent.ExchangeStatus(false, null), new ExchangeEvent.SymbolCreated("SPY", 0, Currency.USD, false), new ExchangeEvent.DecimalsChanged("SPY", 2)), events);

        events.clear();
        exchange.subscribe(events::add);
        assertEquals(List.of(new ExchangeEvent.ExchangeStatus(false, null), new ExchangeEvent.SymbolCreated("SPY", 2, Currency.USD, false)), events);

        assertThrows(UnknownSymbolException.class, () -> exchange.admin().setDecimals("XXX", 2));
        assertThrows(IllegalArgumentException.class, () -> exchange.admin().setDecimals("SPY", -1));
        assertThrows(IllegalArgumentException.class, () -> exchange.admin().createSymbol("QQQ", 9));
    }

    @Test
    void aSymbolHasACurrency() {
        var events = new ArrayList<ExchangeEvent>();
        var euro = new Currency("EUR", "€");
        exchange.admin().createSymbol("SAP", 2, euro);
        exchange.subscribe(events::add);
        exchange.admin().setCurrency("SPY", euro);
        assertEquals(List.of(new ExchangeEvent.ExchangeStatus(false, null), new ExchangeEvent.SymbolCreated("SPY", 0, Currency.USD, false), new ExchangeEvent.SymbolCreated("SAP", 2, euro, false),
            new ExchangeEvent.CurrencyChanged("SPY", euro)), events);

        assertThrows(UnknownSymbolException.class, () -> exchange.admin().setCurrency("XXX", euro));
        assertThrows(IllegalArgumentException.class, () -> new Currency("eur", "€"));
        assertThrows(IllegalArgumentException.class, () -> new Currency("EUR", ""));
        assertThrows(IllegalArgumentException.class, () -> new Currency("EUR", null));
    }

    @Test
    void aPausedSymbolOnlyRejectsNewOrders() {
        long first = alice.submit("SPY", order(SELL, 100, 5)).orderId();
        long second = alice.submit("SPY", order(SELL, 101, 5)).orderId();
        var changes = new ArrayList<ExchangeEvent>();
        exchange.subscribe(changes::add);
        var events = new ArrayList<TraderEvent>();
        bob.subscribe(events::add);

        exchange.admin().setPaused("SPY", true);
        assertEquals(new SubmitResult(second + 1, RejectReason.SYMBOL_PAUSED, 0, List.of()), bob.submit("SPY", order(BUY, 100, 5)));
        assertEquals(List.of(new TraderEvent.Rejected("SPY", second + 1, order(BUY, 100, 5), RejectReason.SYMBOL_PAUSED)), events);
        assertTrue(alice.reduce("SPY", first, 2));
        assertTrue(alice.cancel("SPY", second));

        exchange.admin().setPaused("SPY", false);
        assertEquals(null, bob.submit("SPY", order(BUY, 100, 2)).rejection());
        assertEquals(List.of(), exchange.history().openOrders("alice"));

        assertEquals(List.of(new ExchangeEvent.ExchangeStatus(false, null), new ExchangeEvent.SymbolCreated("SPY", 0, Currency.USD, false), new ExchangeEvent.PausedChanged("SPY", true),
            new ExchangeEvent.PausedChanged("SPY", false)), changes);
        assertThrows(UnknownSymbolException.class, () -> exchange.admin().setPaused("XXX", true));
    }

    @Test
    void aPausedExchangeRejectsNewOrdersInEverySymbol() {
        exchange.admin().createSymbol("QQQ");
        exchange.admin().setPaused("QQQ", true);
        long open = alice.submit("SPY", order(SELL, 100, 5)).orderId();
        var changes = new ArrayList<ExchangeEvent>();
        exchange.subscribe(changes::add);
        changes.clear();

        exchange.admin().setPaused(true);
        exchange.admin().createSymbol("IWM");
        for (var symbol : List.of("SPY", "QQQ", "IWM")) {
            assertEquals(RejectReason.EXCHANGE_PAUSED, bob.submit(symbol, order(BUY, 100, 5)).rejection());
        }
        assertEquals(RejectReason.EXCHANGE_PAUSED, alice.replace("SPY", open, null, 101L).rejection());
        assertTrue(alice.reduce("SPY", open, 2));

        // What each symbol had is still there
        exchange.admin().setPaused(false);
        assertEquals(2, bob.submit("SPY", order(BUY, 100, 2)).filled());
        assertEquals(RejectReason.SYMBOL_PAUSED, bob.submit("QQQ", order(BUY, 100, 5)).rejection());
        assertEquals(List.of(new ExchangeEvent.ExchangeStatus(true, null), new ExchangeEvent.SymbolCreated("IWM", 0, Currency.USD, false),
            new ExchangeEvent.ExchangeStatus(false, null)), changes);
    }

    @Test
    void theExchangeCanCancelOrders() {
        exchange.admin().createSymbol("QQQ");
        long first = alice.submit("SPY", order(SELL, 100, 5)).orderId();
        long second = alice.submit("SPY", order(SELL, 101, 5)).orderId();
        long other = alice.submit("QQQ", order(SELL, 101, 5)).orderId();
        long bobs = bob.submit("SPY", order(BUY, 90, 5)).orderId();
        var events = new ArrayList<TraderEvent>();
        alice.subscribe(events::add);
        events.clear();

        assertTrue(exchange.admin().cancel("alice", "SPY", first));
        assertFalse(exchange.admin().cancel("alice", "SPY", first));
        assertFalse(exchange.admin().cancel("alice", "SPY", bobs));
        assertEquals(List.of(second), exchange.admin().cancelAll("alice", "SPY"));
        assertEquals(List.of(other), exchange.admin().cancelAll("alice"));
        assertEquals(List.of(
            new TraderEvent.Canceled("SPY", first, 5, CancelReason.BY_EXCHANGE),
            new TraderEvent.Canceled("SPY", second, 5, CancelReason.BY_EXCHANGE),
            new TraderEvent.Canceled("QQQ", other, 5, CancelReason.BY_EXCHANGE)), events);
        assertEquals(1, exchange.history().openOrders("bob").size());
    }

    @Test
    void clearingASymbolCancelsTheOrdersOfEverybody() {
        exchange.admin().createSymbol("QQQ");
        long first = alice.submit("SPY", order(SELL, 100, 5)).orderId();
        long second = bob.submit("SPY", order(BUY, 90, 5)).orderId();
        long waiting = alice.submit("SPY", new Order(SELL, 5, 80L, true, true, 0, null, new Trigger(null, 85L))).orderId();
        long other = alice.submit("QQQ", order(SELL, 100, 5)).orderId();
        var events = new ArrayList<TraderEvent>();
        bob.subscribe(events::add);
        events.clear();

        assertEquals(List.of(first, second, waiting), exchange.admin().clear("SPY"));
        assertEquals(List.of(), exchange.admin().clear("SPY"));
        assertEquals(List.of(new TraderEvent.Canceled("SPY", second, 5, CancelReason.BY_EXCHANGE)), events);
        assertEquals(List.of(other), exchange.history().openOrders("alice").stream().map(TraderEvent.Open::orderId).toList());
        assertThrows(UnknownSymbolException.class, () -> exchange.admin().clear("XXX"));
    }

    @Test
    void anAnnouncementIsForEverybody() {
        var before = new ArrayList<ExchangeEvent>();
        exchange.subscribe(before::add);
        before.clear();
        exchange.admin().setAnnouncement("Closed tomorrow");
        exchange.admin().setPaused(true);
        var after = new ArrayList<ExchangeEvent>();
        exchange.subscribe(after::add);
        exchange.admin().setAnnouncement(null);

        assertEquals(List.of(new ExchangeEvent.ExchangeStatus(false, "Closed tomorrow"), new ExchangeEvent.ExchangeStatus(true, "Closed tomorrow"), new ExchangeEvent.ExchangeStatus(true, null)), before);
        assertEquals(new ExchangeEvent.ExchangeStatus(true, "Closed tomorrow"), after.getFirst());
    }

    @Test
    void cancelingAllIsOnlyForTheOwnOrders() {
        exchange.admin().createSymbol("QQQ");
        long a = alice.submit("SPY", order(BUY, 98, 1)).orderId();
        long b = alice.submit("QQQ", order(BUY, 50, 1)).orderId();
        long c = alice.submit("SPY", order(SELL, 102, 1)).orderId();
        bob.submit("SPY", order(BUY, 98, 4));

        assertEquals(List.of(a, c), alice.cancelAll("SPY"));
        assertEquals(List.of(), alice.cancelAll("SPY"));
        assertEquals(List.of(b), alice.cancelAll());
        assertEquals(1, exchange.history().openOrders("bob").size());
        assertThrows(UnknownSymbolException.class, () -> alice.cancelAll("XXX"));
    }

    @Test
    void aFailingListenerDoesNotAffectTheOthers() {
        var events = new ArrayList<TraderEvent>();
        alice.subscribe(e -> {
            throw new IllegalStateException("bug");
        });
        alice.subscribe(events::add);

        assertDoesNotThrow(() -> alice.submit("SPY", order(BUY, 1, 1)));
        assertEquals(1, events.size());
    }

    @Test
    void disconnectingASubscriptionStopsOnlyThatOne() {
        var first = new ArrayList<TraderEvent>();
        var second = new ArrayList<TraderEvent>();
        var subscription = alice.subscribe(first::add);
        alice.subscribe(second::add);

        subscription.disconnect();
        alice.submit("SPY", order(BUY, 1, 1));

        assertEquals(0, first.size());
        assertEquals(1, second.size());
    }

    @Test
    void aClosedConnectionKeepsItsOrders() {
        long id = alice.submit("SPY", order(BUY, 1, 1)).orderId();
        alice.close();

        assertThrows(IllegalStateException.class, () -> alice.cancel("SPY", id));
        try (var again = exchange.connectTrader("alice")) {
            assertTrue(again.cancel("SPY", id));
        }
    }

    @Test
    void connectionsOfTheSameParticipantShareOrdersAndEvents() {
        var second = exchange.connectTrader("alice");
        var toFirst = new ArrayList<TraderEvent>();
        var toSecond = new ArrayList<TraderEvent>();
        alice.subscribe(toFirst::add);
        second.subscribe(toSecond::add);

        long id = alice.submit("SPY", order(BUY, 1, 2)).orderId();
        assertTrue(second.reduce("SPY", id, 1));
        assertEquals(2, toFirst.size());
        assertEquals(toFirst, toSecond);

        second.close();
        assertTrue(alice.cancel("SPY", id));
        assertEquals(3, toFirst.size());
        assertEquals(2, toSecond.size());
    }

    @Test
    void submitTellsWhatHappened() {
        long old = alice.submit("SPY", order(SELL, 100, 5)).orderId();

        assertEquals(new SubmitResult(old + 1, null, 0, List.of(old)), alice.submit("SPY", order(BUY, 100, 5)));
        assertEquals(new SubmitResult(old + 2, null, 5, List.of()), bob.submit("SPY", order(SELL, 100, 7)));
        assertEquals(new SubmitResult(old + 3, RejectReason.UNKNOWN_SYMBOL, 0, List.of()), alice.submit("XXX", order(BUY, 100, 5)));
    }

    @Test
    void anOrderIsCanceledWhenItExpires() throws InterruptedException {
        var expiresAt = Instant.now().plusMillis(150).truncatedTo(ChronoUnit.MICROS);
        var events = new LinkedBlockingQueue<TraderEvent>();
        alice.subscribe(events::add);

        long id = alice.submit("SPY", new Order(BUY, 5, 100L, true, true, 0, expiresAt, null)).orderId();
        assertEquals(List.of(new TraderEvent.Open("SPY", id, new Order(BUY, 5, 100L, true, true, 0, expiresAt, null))), exchange.history().openOrders("alice"));

        events.take();
        assertEquals(new TraderEvent.Canceled("SPY", id, 5, CancelReason.EXPIRED), events.poll(5, TimeUnit.SECONDS));
        assertFalse(Instant.now().isBefore(expiresAt));
        assertEquals(List.of(), exchange.history().openOrders("alice"));
    }

    @Test
    void aReplacedOrderIsAnotherOneForTheMarket() {
        long id = alice.submit("SPY", order(BUY, 98, 5)).orderId();
        var events = new ArrayList<SymbolEvent>();
        exchange.subscribeSymbol("SPY", events::add);
        events.clear();

        assertEquals(new SubmitResult(id, null, 0, List.of()), alice.replace("SPY", id, 7L, 99L));
        assertEquals(List.of(
            new SymbolEvent.OrderDeleted("SPY", id),
            new SymbolEvent.OrderAdded("SPY", id, BUY, new PriceQty(99, 7)),
            new SymbolEvent.LevelUpdated("SPY", BUY, 98, 0),
            new SymbolEvent.TopOfBook("SPY", new PriceQty(99, 7), null),
            new SymbolEvent.LevelUpdated("SPY", BUY, 99, 7)), events);

        assertEquals(RejectReason.UNKNOWN_ORDER, bob.replace("SPY", id, 1L, null).rejection());
        assertEquals(RejectReason.UNKNOWN_SYMBOL, alice.replace("XXX", id, 1L, null).rejection());
        assertThrows(IllegalArgumentException.class, () -> alice.replace("SPY", id, null, 0L));
    }

    @Test
    void theMarketDoesNotSeeTheOrdersThatWait() {
        var events = new ArrayList<SymbolEvent>();
        exchange.subscribeSymbol("SPY", events::add);

        long id = alice.submit("SPY", new Order(SELL, 5, 100L, true, true, 0, null, new Trigger(null, 90L))).orderId();
        alice.reduce("SPY", id, 3);
        alice.replace("SPY", id, 4L, 101L);
        alice.cancel("SPY", id);

        assertEquals(List.of(), events);
    }

    // Everything that happened to alice, with ids from 0
    private List<TraderUpdate> makeEvents() {
        alice.submit("SPY", order(SELL, 100, 5));
        bob.submit("SPY", order(BUY, 100, 2));
        alice.submit("SPY", order(SELL, 101, 5));
        var all = new ArrayList<TraderUpdate>();
        alice.follow(-1L, all::add);
        return all;
    }

    @Test
    void followingStartsWithTheOpenOrdersAndWhereItGoesOn() {
        makeEvents();
        var updates = new ArrayList<TraderUpdate>();
        alice.follow(null, updates::add);
        alice.cancelAll();

        assertEquals(List.of(
            new TraderUpdate(null, null, new TraderEvent.Open("SPY", 0, order(SELL, 100, 3))),
            new TraderUpdate(null, null, new TraderEvent.Open("SPY", 2, order(SELL, 101, 5))),
            new TraderUpdate(3L, null, null)), updates.subList(0, 3));
        assertEquals(List.of(4L, 5L), updates.subList(3, 5).stream().map(TraderUpdate::id).toList());
    }

    @Test
    void followingGoesOnAfterAnyEvent() {
        var all = makeEvents();
        // 1 is bob's
        assertEquals(List.of(0L, 2L, 3L, 3L), all.stream().map(TraderUpdate::id).toList());
        assertEquals(null, all.getLast().event());

        for (long after = 0; after <= 3; after++) {
            var updates = new ArrayList<TraderUpdate>();
            long last = after;
            alice.follow(last, updates::add);
            assertEquals(all.stream().filter(u -> u.id() > last || u.event() == null).toList(), updates);
        }
        assertThrows(IllegalArgumentException.class, () -> alice.follow(4L, u -> {}));
    }

    @Test
    void nothingIsMissingNorRepeatedWhenFollowingWhileThingsHappen() throws Exception {
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var operations = threads.submit(() -> {
                for (int i = 0; i < 3_000; i++) alice.cancel("SPY", alice.submit("SPY", order(BUY, 1, 1)).orderId());
            });
            var followers = new ArrayList<List<Long>>();
            while (!operations.isDone()) {
                var ids = Collections.synchronizedList(new ArrayList<Long>());
                alice.follow(-1L, u -> {
                    if (u.event() != null) ids.add(u.id());
                });
                followers.add(ids);
                Thread.sleep(5);
            }
            operations.get();
            var expected = LongStream.range(0, 6_000).boxed().toList();
            for (var ids : followers) assertEquals(expected, ids);
        }
    }
}
