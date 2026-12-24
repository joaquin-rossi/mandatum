package mandatum.internal;

import static mandatum.Side.BUY;
import static mandatum.Side.SELL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import mandatum.CancelReason;
import mandatum.Order;
import mandatum.PriceQty;
import mandatum.RejectReason;
import mandatum.Side;

class BookTest {
    private final List<BookEvent> events = new ArrayList<>();
    private final AtomicLong tradeIds = new AtomicLong();
    private final Book book = new Book("SPY", tradeIds::getAndIncrement, operation -> {
        events.clear();
        events.addAll(operation);
        return CompletableFuture.completedFuture(null);
    });
    private long nextOrderId = 1;

    private long submit(String owner, Side side, long price, long qty) {
        long id = nextOrderId++;
        book.submit(owner, id, new Order(side, new PriceQty(price, qty)));
        return id;
    }

    private <E extends BookEvent> List<E> events(Class<E> type) {
        return events.stream().filter(type::isInstance).map(type::cast).toList();
    }

    private List<PriceQty> fills() {
        return events(BookEvent.Matched.class).stream().map(BookEvent.Matched::fill).toList();
    }

    private static PriceQty pq(long price, long qty) {
        return new PriceQty(price, qty);
    }

    @Test
    void cancelingAllIsOneOperation() {
        long a = submit("alice", BUY, 99, 1);
        long b = submit("alice", BUY, 99, 2);
        submit("bob", BUY, 99, 5);
        long c = submit("alice", SELL, 101, 3);

        assertEquals(List.of(a, b, c), book.cancelAll("alice").orderIds());
        assertEquals(List.of(
            new BookEvent.Canceled("SPY", "alice", a, 1, CancelReason.REQUESTED),
            new BookEvent.Canceled("SPY", "alice", b, 2, CancelReason.REQUESTED),
            new BookEvent.Canceled("SPY", "alice", c, 3, CancelReason.REQUESTED),
            new BookEvent.LevelChanged("SPY", BUY, 99, 5, pq(99, 5), null),
            new BookEvent.LevelChanged("SPY", SELL, 101, 0, pq(99, 5), null)), events);
    }

    @Test
    void ordersThatDoNotCrossRest() {
        submit("alice", BUY, 99, 1);
        submit("alice", BUY, 98, 2);
        submit("bob", SELL, 101, 3);
        submit("bob", SELL, 100, 4);

        assertEquals(List.of(pq(99, 1), pq(98, 2)), book.depth(BUY));
        assertEquals(List.of(pq(100, 4), pq(101, 3)), book.depth(SELL));
        assertEquals(List.of(), fills());
    }

    @Test
    void matchesBestPriceFirstAtTheBookPrice() {
        submit("alice", SELL, 101, 3);
        submit("alice", SELL, 100, 2);
        submit("bob", BUY, 101, 5);

        assertEquals(List.of(pq(100, 2), pq(101, 3)), fills());
        assertNull(book.top(SELL));
        assertNull(book.top(BUY));
    }

    @Test
    void sellMatchesHighestBidFirst() {
        submit("alice", BUY, 99, 1);
        submit("alice", BUY, 100, 1);
        submit("bob", SELL, 99, 2);

        assertEquals(List.of(pq(100, 1), pq(99, 1)), fills());
    }

    @Test
    void matchesInOrderOfArrivalWithinALevel() {
        long first = submit("alice", SELL, 100, 1);
        long second = submit("carol", SELL, 100, 1);
        submit("bob", BUY, 100, 2);

        assertEquals(List.of(first, second), events(BookEvent.Matched.class).stream().map(m -> m.bookOrder().orderId()).toList());
    }

    @Test
    void restsWhatIsLeftAndStopsAtTheLimit() {
        submit("alice", SELL, 100, 2);
        submit("alice", SELL, 102, 9);
        long id = submit("bob", BUY, 101, 5);

        assertEquals(List.of(pq(100, 2)), fills());
        assertEquals(pq(101, 3), book.top(BUY));
        assertEquals(List.of(new BookEvent.Rested("SPY", "bob", id, BUY, pq(101, 3))), events(BookEvent.Rested.class));
    }

    @Test
    void aMatchTellsWhatIsLeftOfBothOrders() {
        long sell = submit("alice", SELL, 100, 5);
        long buy = submit("bob", BUY, 100, 2);

        assertEquals(List.of(
            new BookEvent.Submitted("SPY", "bob", buy, new Order(BUY, pq(100, 2))),
            new BookEvent.Matched("SPY", 0, pq(100, 2), BUY,
                new BookEvent.MatchedOrder("alice", sell, 3), new BookEvent.MatchedOrder("bob", buy, 0)),
            new BookEvent.LevelChanged("SPY", SELL, 100, 3, null, pq(100, 3))
        ), events);
    }

    @Test
    void aSweptLevelIsNotifiedOnceWithItsFinalQty() {
        submit("alice", SELL, 100, 1);
        submit("carol", SELL, 100, 1);
        submit("alice", SELL, 100, 1);
        submit("bob", BUY, 100, 2);

        assertEquals(List.of(new BookEvent.LevelChanged("SPY", SELL, 100, 1, null, pq(100, 1))), events(BookEvent.LevelChanged.class));
    }

    @Test
    void cancelRemovesTheOrder() {
        long id = submit("alice", BUY, 100, 5);

        assertTrue(book.cancel("alice", id).ok());
        assertEquals(List.of(
            new BookEvent.Canceled("SPY", "alice", id, 5, CancelReason.REQUESTED),
            new BookEvent.LevelChanged("SPY", BUY, 100, 0, null, null)
        ), events);
        assertEquals(List.of(), book.restingOrders());
    }

    @Test
    void someoneElsesOrderLooksUnknown() {
        long id = submit("alice", BUY, 100, 5);

        assertFalse(book.cancel("bob", id).ok());
        assertEquals(List.of(new BookEvent.CancelRejected("SPY", "bob", id, RejectReason.UNKNOWN_ORDER)), events);
        assertFalse(book.reduce("bob", id, 1).ok());
        assertEquals(List.of(new BookEvent.ReduceRejected("SPY", "bob", id, 1, RejectReason.UNKNOWN_ORDER)), events);
        assertEquals(pq(100, 5), book.top(BUY));
    }

    @Test
    void aFilledOrderCannotBeCanceled() {
        long id = submit("alice", BUY, 100, 5);
        submit("bob", SELL, 100, 5);

        assertFalse(book.cancel("alice", id).ok());
    }

    @Test
    void reduceKeepsThePriority() {
        long first = submit("alice", SELL, 100, 5);
        submit("carol", SELL, 100, 5);

        assertTrue(book.reduce("alice", first, 2).ok());
        assertEquals(pq(100, 7), book.top(SELL));

        submit("bob", BUY, 100, 1);
        assertEquals(first, events(BookEvent.Matched.class).getFirst().bookOrder().orderId());
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 5, 6})
    void reduceOnlyToLessThanWhatIsLeft(long qty) {
        long id = submit("alice", SELL, 100, 5);

        assertFalse(book.reduce("alice", id, qty).ok());
        assertEquals(List.of(new BookEvent.ReduceRejected("SPY", "alice", id, qty, RejectReason.INVALID_QTY)), events);
        assertEquals(pq(100, 5), book.top(SELL));
    }

    @Test
    void aSelfTradeCancelsTheOlderOrder() {
        long old = submit("alice", SELL, 100, 5);
        long id = submit("alice", BUY, 100, 3);

        assertEquals(List.of(
            new BookEvent.Submitted("SPY", "alice", id, new Order(BUY, pq(100, 3))),
            new BookEvent.Canceled("SPY", "alice", old, 5, CancelReason.SELF_TRADE),
            new BookEvent.Rested("SPY", "alice", id, BUY, pq(100, 3)),
            new BookEvent.LevelChanged("SPY", SELL, 100, 0, pq(100, 3), null),
            new BookEvent.LevelChanged("SPY", BUY, 100, 3, pq(100, 3), null)
        ), events);
    }

    @Test
    void theMatchingGoesOnAfterASelfTrade() {
        submit("bob", SELL, 100, 1);
        long own1 = submit("alice", SELL, 100, 5);
        submit("carol", SELL, 100, 1);
        long own2 = submit("alice", SELL, 101, 5);
        submit("bob", SELL, 101, 4);
        submit("alice", BUY, 101, 4);

        assertEquals(List.of(pq(100, 1), pq(100, 1), pq(101, 2)), fills());
        assertEquals(List.of(own1, own2), events(BookEvent.Canceled.class).stream().map(BookEvent.Canceled::orderId).toList());
        assertEquals(List.of(pq(101, 2)), book.depth(SELL));
        assertNull(book.top(BUY));
    }

    @Test
    void ownOrdersThatWouldNotBeReachedAreKept() {
        submit("bob", SELL, 100, 3);
        submit("alice", SELL, 100, 5);
        submit("alice", SELL, 102, 5);
        submit("alice", BUY, 100, 3);

        assertEquals(List.of(), events(BookEvent.Canceled.class));
        assertEquals(List.of(pq(100, 5), pq(102, 5)), book.depth(SELL));
    }

    @Test
    void aPartiallyFilledOrderIsCanceledForWhatIsLeft() {
        long old = submit("alice", SELL, 100, 5);
        submit("bob", BUY, 100, 2);
        submit("alice", BUY, 100, 1);

        assertEquals(List.of(new BookEvent.Canceled("SPY", "alice", old, 3, CancelReason.SELF_TRADE)), events(BookEvent.Canceled.class));
    }
}
