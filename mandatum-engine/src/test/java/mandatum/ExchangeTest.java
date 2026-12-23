package mandatum;

import static mandatum.Side.BUY;
import static mandatum.Side.SELL;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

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

        long sell = alice.submit("SPY", order(SELL, 100, 5));
        long buy = bob.submit("SPY", order(BUY, 100, 2));

        assertEquals(List.of(
            new TraderEvent.Submitted("SPY", sell, order(SELL, 100, 5)),
            new TraderEvent.Filled("SPY", sell, 0, new PriceQty(100, 2), 3)), toAlice);
        assertEquals(List.of(
            new TraderEvent.Submitted("SPY", buy, order(BUY, 100, 2)),
            new TraderEvent.Filled("SPY", buy, 0, new PriceQty(100, 2), 0)), toBob);
    }

    @Test
    void theTraderIsToldAboutASelfTrade() {
        long old = alice.submit("SPY", order(SELL, 100, 5));
        var events = new ArrayList<TraderEvent>();
        var trades = new ArrayList<SymbolEvent>();
        alice.subscribe(events::add);
        events.clear();
        exchange.subscribeSymbol("SPY", SymbolEvent.Trade.class, trades::add);

        long id = alice.submit("SPY", order(BUY, 100, 5));

        assertEquals(List.of(
            new TraderEvent.Submitted("SPY", id, order(BUY, 100, 5)),
            new TraderEvent.Canceled("SPY", old, 5, CancelReason.SELF_TRADE)), events);
        assertEquals(List.of(), trades);
    }

    @Test
    void unknownSymbolIsRejected() {
        var events = new ArrayList<TraderEvent>();
        alice.subscribe(events::add);

        long id = alice.submit("XXX", order(BUY, 1, 1));
        assertFalse(alice.cancel("XXX", id));
        assertFalse(alice.reduce("XXX", id, 1));

        assertEquals(List.of(
            new TraderEvent.Rejected("XXX", id, order(BUY, 1, 1), RejectReason.UNKNOWN_SYMBOL),
            new TraderEvent.CancelRejected("XXX", id, RejectReason.UNKNOWN_SYMBOL),
            new TraderEvent.ReduceRejected("XXX", id, 1, RejectReason.UNKNOWN_SYMBOL)), events);
    }

    @Test
    void symbolsAreUnique() {
        assertThrows(IllegalArgumentException.class, () -> exchange.admin().createSymbol("SPY"));
        assertThrows(IllegalArgumentException.class, () -> exchange.subscribeSymbol("XXX", e -> {}));
    }

    @Test
    void subscribingLateSendsTheOpenOrdersOfEverySymbol() {
        exchange.admin().createSymbol("QQQ");
        long a = alice.submit("SPY", order(SELL, 100, 5));
        long b = alice.submit("QQQ", order(BUY, 50, 1));
        bob.submit("SPY", order(BUY, 100, 2));
        bob.submit("SPY", order(BUY, 90, 2));

        var events = new ArrayList<TraderEvent>();
        alice.subscribe(events::add);

        assertEquals(List.of(
            new TraderEvent.Open("SPY", a, SELL, new PriceQty(100, 3)),
            new TraderEvent.Open("QQQ", b, BUY, new PriceQty(50, 1))), events);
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
        long sell = alice.submit("SPY", order(SELL, 100, 5));
        var events = new ArrayList<SymbolEvent>();
        exchange.subscribeSymbol("SPY", Set.of(SymbolEvent.OrderExecuted.class, SymbolEvent.OrderDeleted.class), events::add);

        bob.submit("SPY", order(BUY, 100, 2));
        alice.cancel("SPY", sell);

        assertEquals(List.of(
            new SymbolEvent.OrderExecuted("SPY", sell, 0, new PriceQty(100, 2), 3),
            new SymbolEvent.OrderDeleted("SPY", sell)), events);
    }

    @Test
    void exchangeSubscriptionStartsWithTheExistingSymbols() {
        var events = new ArrayList<ExchangeEvent>();
        exchange.subscribe(events::add);
        exchange.admin().createSymbol("QQQ");

        assertEquals(List.of(new ExchangeEvent.SymbolCreated("SPY"), new ExchangeEvent.SymbolCreated("QQQ")), events);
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
    void oneConnectionPerParticipantAtATime() {
        long id = alice.submit("SPY", order(BUY, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> exchange.connectTrader("alice"));

        alice.close();
        assertThrows(IllegalStateException.class, () -> alice.cancel("SPY", id));

        // The orders are kept
        try (var again = exchange.connectTrader("alice")) {
            assertTrue(again.cancel("SPY", id));
        }
    }
}
