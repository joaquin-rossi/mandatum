package mandatum.internal;

import static mandatum.Side.BUY;
import static mandatum.Side.SELL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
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
import mandatum.Trigger;

class BookTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private final List<BookEvent> events = new ArrayList<>();
    private final AtomicLong tradeIds = new AtomicLong();
    private final Book book = new Book("SPY", tradeIds::getAndIncrement, () -> false, operation -> {
        events.clear();
        events.addAll(operation);
        return CompletableFuture.completedFuture(null);
    });
    private long nextOrderId = 1;

    private long submit(String owner, Side side, long price, long qty) {
        long id = nextOrderId++;
        submit(owner, id, new Order(side, new PriceQty(price, qty)));
        return id;
    }

    private Book.Submission submit(String owner, long id, Order order) {
        return book.submit(owner, id, order, NOW);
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

        assertEquals(List.of(a, b, c), book.cancelAll("alice", CancelReason.REQUESTED).orderIds());
        assertEquals(List.of(
            new BookEvent.Canceled("SPY", "alice", a, 1, CancelReason.REQUESTED, true),
            new BookEvent.Canceled("SPY", "alice", b, 2, CancelReason.REQUESTED, true),
            new BookEvent.Canceled("SPY", "alice", c, 3, CancelReason.REQUESTED, true),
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

        assertEquals(List.of(first, second), events(BookEvent.Matched.class).stream().map(m -> m.maker().orderId()).toList());
    }

    @Test
    void restsWhatIsLeftAndStopsAtTheLimit() {
        submit("alice", SELL, 100, 2);
        submit("alice", SELL, 102, 9);
        long id = submit("bob", BUY, 101, 5);

        assertEquals(List.of(pq(100, 2)), fills());
        assertEquals(pq(101, 3), book.top(BUY));
        assertEquals(List.of(new BookEvent.Opened("SPY", "bob", id, new Order(BUY, pq(101, 3)))), events(BookEvent.Opened.class));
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

        assertTrue(book.cancel("alice", id, CancelReason.REQUESTED).ok());
        assertEquals(List.of(
            new BookEvent.Canceled("SPY", "alice", id, 5, CancelReason.REQUESTED, true),
            new BookEvent.LevelChanged("SPY", BUY, 100, 0, null, null)
        ), events);
        assertEquals(List.of(), book.restingOrders());
    }

    @Test
    void someoneElsesOrderLooksUnknown() {
        long id = submit("alice", BUY, 100, 5);

        assertFalse(book.cancel("bob", id, CancelReason.REQUESTED).ok());
        assertEquals(List.of(new BookEvent.CancelRejected("SPY", "bob", id, RejectReason.UNKNOWN_ORDER)), events);
        assertFalse(book.reduce("bob", id, 1).ok());
        assertEquals(List.of(new BookEvent.ReduceRejected("SPY", "bob", id, 1, RejectReason.UNKNOWN_ORDER)), events);
        assertEquals(pq(100, 5), book.top(BUY));
    }

    @Test
    void aFilledOrderCannotBeCanceled() {
        long id = submit("alice", BUY, 100, 5);
        submit("bob", SELL, 100, 5);

        assertFalse(book.cancel("alice", id, CancelReason.REQUESTED).ok());
    }

    @Test
    void reduceKeepsThePriority() {
        long first = submit("alice", SELL, 100, 5);
        submit("carol", SELL, 100, 5);

        assertTrue(book.reduce("alice", first, 2).ok());
        assertEquals(pq(100, 7), book.top(SELL));

        submit("bob", BUY, 100, 1);
        assertEquals(first, events(BookEvent.Matched.class).getFirst().maker().orderId());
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
            new BookEvent.Canceled("SPY", "alice", old, 5, CancelReason.SELF_TRADE, true),
            new BookEvent.Opened("SPY", "alice", id, new Order(BUY, pq(100, 3))),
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

        assertEquals(List.of(new BookEvent.Canceled("SPY", "alice", old, 3, CancelReason.SELF_TRADE, true)), events(BookEvent.Canceled.class));
    }

    @Test
    void whatCannotStayOnTheBookIsCanceled() {
        submit("alice", SELL, 100, 2);
        submit("alice", SELL, 102, 9);

        var submission = submit("bob", 9, new Order(BUY, 5, 101L, true, false, 0, null, null));

        assertNull(submission.rejection());
        assertEquals(2, submission.filled());
        assertEquals(List.of(new BookEvent.Canceled("SPY", "bob", 9, 3, CancelReason.CANNOT_MAKE, false)), events(BookEvent.Canceled.class));
        assertEquals(List.of(), events(BookEvent.Opened.class));
        assertNull(book.top(BUY));
    }

    @Test
    void withoutAPriceItTradesAtAnyPrice() {
        submit("alice", BUY, 100, 2);
        submit("alice", BUY, 1, 2);

        var submission = submit("bob", 9, new Order(SELL, 5, null, true, false, 0, null, null));

        assertEquals(4, submission.filled());
        assertEquals(List.of(pq(100, 2), pq(1, 2)), fills());
        assertNull(book.top(SELL));
    }

    // Even if it is with an own order
    @ParameterizedTest
    @ValueSource(strings = {"alice", "bob"})
    void anOrderThatCannotTakeIsRejectedIfItWould(String owner) {
        long sell = submit("alice", SELL, 100, 2);
        var order = new Order(BUY, 5, 100L, false, true, 0, null, null);

        assertEquals(RejectReason.WOULD_TAKE, submit(owner, 9, order).rejection());
        assertEquals(List.of(new BookEvent.Rejected("SPY", owner, 9, order, RejectReason.WOULD_TAKE)), events);
        assertEquals(List.of(sell), book.restingOrders().stream().map(BookEvent.Opened::orderId).toList());

        assertNull(submit(owner, 10, new Order(BUY, 5, 99L, false, true, 0, null, null)).rejection());
        assertEquals(pq(99, 5), book.top(BUY));
    }

    @Test
    void anOrderThatDoesNotTradeItsMinimumChangesNothing() {
        submit("alice", SELL, 100, 2);
        submit("bob", SELL, 100, 9);
        submit("carol", SELL, 101, 1);
        submit("carol", SELL, 102, 9);

        // Own orders do not count, and are not canceled either
        assertEquals(RejectReason.MIN_FILL, submit("bob", 9, new Order(BUY, 5, 101L, true, true, 4, null, null)).rejection());
        assertEquals(List.of(pq(100, 11), pq(101, 1), pq(102, 9)), book.depth(SELL));

        var submission = submit("bob", 10, new Order(BUY, 5, 101L, true, true, 3, null, null));
        assertNull(submission.rejection());
        assertEquals(3, submission.filled());
        assertEquals(1, submission.selfTrades().size());
        assertEquals(pq(101, 2), book.top(BUY));
    }

    @Test
    void theMinimumMayBeAllOfIt() {
        submit("alice", SELL, 100, 4);

        assertEquals(RejectReason.MIN_FILL, submit("bob", 9, new Order(BUY, 5, 100L, true, false, 5, null, null)).rejection());
        submit("alice", SELL, 100, 4);
        assertEquals(5, submit("bob", 10, new Order(BUY, 5, 100L, true, false, 5, null, null)).filled());
        assertEquals(pq(100, 3), book.top(SELL));
    }

    @Test
    void anExpiredOrderDoesNotTrade() {
        submit("alice", 1, new Order(SELL, 5, 100L, true, true, 0, NOW.plusSeconds(1), null));
        submit("alice", 2, new Order(SELL, 5, 100L, true, true, 0, NOW.plusSeconds(3), null));

        book.expire(NOW.plusMillis(999));
        assertEquals(pq(100, 10), book.top(SELL));

        // Although nobody had checked yet
        var submission = book.submit("bob", 9, new Order(BUY, pq(100, 6)), NOW.plusSeconds(1));
        assertEquals(5, submission.filled());
        assertEquals(List.of(2L), events(BookEvent.Matched.class).stream().map(m -> m.maker().orderId()).toList());

        book.expire(NOW.plusSeconds(4));
        assertEquals(List.of(9L), book.restingOrders().stream().map(BookEvent.Opened::orderId).toList());
    }

    @Test
    void expiringCancels() {
        submit("alice", 1, new Order(SELL, 5, 100L, true, true, 0, NOW.plusSeconds(1), null));
        submit("bob", BUY, 100, 2);
        book.expire(NOW.plusSeconds(1));

        assertEquals(List.of(
            new BookEvent.Canceled("SPY", "alice", 1, 3, CancelReason.EXPIRED, true),
            new BookEvent.LevelChanged("SPY", SELL, 100, 0, null, null)), events);
        assertFalse(book.cancel("alice", 1, CancelReason.REQUESTED).ok());
    }

    @Test
    void anOrderThatAlreadyExpiredIsRejected() {
        assertEquals(RejectReason.EXPIRED, submit("alice", 1, new Order(SELL, 5, 100L, true, true, 0, NOW, null)).rejection());
        assertEquals(List.of(), book.restingOrders());
    }

    private void trade(long price) {
        submit("dave", SELL, price, 1);
        submit("erin", BUY, price, 1);
        assertEquals(List.of(pq(price, 1)), fills().subList(0, 1));
    }

    private static Order waiting(Side side, Long price, long qty, Long above, Long below) {
        return new Order(side, qty, price, true, price != null, 0, null, new Trigger(above, below));
    }

    private List<Long> triggered() {
        return events(BookEvent.Triggered.class).stream().map(BookEvent.Triggered::orderId).toList();
    }

    @Test
    void anOrderWaitsUntilATradeGetsToItsTrigger() {
        submit("alice", 50, waiting(BUY, 105L, 5, 102L, null));
        submit("alice", 51, waiting(BUY, 90L, 5, null, 98L));
        assertEquals(List.of(), book.restingOrders());

        trade(100);
        assertEquals(List.of(), triggered());
        trade(103);
        assertEquals(List.of(50L), triggered());
        assertEquals(List.of(pq(105, 5)), book.depth(BUY));
        submit("bob", SELL, 105, 5);
        trade(98);
        assertEquals(List.of(51L), triggered());
        assertEquals(List.of(pq(90, 5)), book.depth(BUY));
    }

    @Test
    void aTriggerThatAlreadyFiredDoesNotWait() {
        trade(100);
        submit("bob", SELL, 104, 3);

        var submission = submit("alice", 50, waiting(BUY, 105L, 5, 100L, null));

        assertEquals(3, submission.filled());
        assertEquals(List.of(50L), triggered());
        assertEquals(pq(105, 2), book.top(BUY));
    }

    @Test
    void firedOrdersEnterAfterTheOneThatTradesAndCanFireOthers() {
        submit("bob", BUY, 100, 1);
        submit("bob", BUY, 99, 1);
        submit("bob", BUY, 97, 2);
        submit("bob", BUY, 95, 1);
        submit("carol", 60, waiting(SELL, null, 1, null, 97L));
        submit("alice", 50, waiting(SELL, null, 2, null, 99L));
        // Two at the same price: the oldest first
        submit("alice", 52, waiting(SELL, 96L, 1, null, 97L));

        submit("dave", 70, new Order(SELL, pq(99, 2)));

        assertEquals(List.of(50L, 52L, 60L), triggered());
        assertEquals(List.of(pq(100, 1), pq(99, 1), pq(97, 2), pq(95, 1)), fills());
        assertEquals(List.of(70L, 70L, 50L, 60L), events(BookEvent.Matched.class).stream().map(m -> m.taker().orderId()).toList());
        assertEquals(List.of(pq(96, 1)), book.depth(SELL));
        // Each level once, as it ends
        assertEquals(5, events(BookEvent.LevelChanged.class).size());
    }

    // The last price is not the only one that counts
    @Test
    void everyPriceOfASweepFires() {
        trade(105);
        submit("alice", SELL, 100, 1);
        submit("alice", SELL, 103, 1);
        submit("carol", 60, waiting(SELL, 110L, 1, null, 101L));

        submit("bob", BUY, 103, 2);

        assertEquals(List.of(60L), triggered());
    }

    @Test
    void theConditionsAreCheckedWhenTheTriggerFires() {
        submit("alice", 50, new Order(BUY, 5, 200L, true, true, 3, null, new Trigger(100L, null)));
        submit("alice", 51, new Order(BUY, 5, 200L, false, true, 0, null, new Trigger(100L, null)));
        submit("bob", SELL, 150, 1);
        trade(100);

        assertEquals(List.of(
            new BookEvent.Canceled("SPY", "alice", 50, 5, CancelReason.MIN_FILL, false),
            new BookEvent.Canceled("SPY", "alice", 51, 5, CancelReason.WOULD_TAKE, false)), events(BookEvent.Canceled.class));
        assertEquals(pq(150, 1), book.top(SELL));
    }

    @Test
    void anOrderThatWaitsCanBeChangedAndCanceled() {
        submit("alice", 50, new Order(BUY, 9, 105L, true, true, 3, NOW.plusSeconds(1), new Trigger(102L, null)));
        assertFalse(book.reduce("alice", 50, 2).ok());
        assertTrue(book.reduce("alice", 50, 8).ok());
        assertNull(book.replace("alice", 50, 7L, 106L, NOW).rejection());
        assertEquals(new Order(BUY, 7, 106L, true, true, 3, NOW.plusSeconds(1), new Trigger(102L, null)), book.openOrders("alice").getFirst().order());

        submit("alice", 51, waiting(BUY, 105L, 5, 102L, null));
        assertEquals(List.of(50L, 51L), book.cancelAll("alice", CancelReason.REQUESTED).orderIds());
        submit("alice", 52, new Order(BUY, 9, null, true, false, 0, NOW.plusSeconds(1), new Trigger(102L, null)));
        book.expire(NOW.plusSeconds(1));
        assertEquals(List.of(new BookEvent.Canceled("SPY", "alice", 52, 9, CancelReason.EXPIRED, false)), events);
        trade(110);
        assertEquals(List.of(), triggered());
    }

    @Test
    void replacingEntersAgain() {
        long first = submit("alice", BUY, 100, 5);
        long second = submit("bob", BUY, 100, 5);
        submit("carol", SELL, 102, 3);

        // More qty: behind the others
        assertNull(book.replace("alice", first, 6L, null, NOW).rejection());
        assertEquals(List.of(second, first), book.restingOrders().stream().map(BookEvent.Opened::orderId).filter(id -> id <= second).toList());

        // A price that trades
        var replaced = book.replace("alice", first, null, 102L, NOW);
        assertEquals(3, replaced.filled());
        assertEquals(List.of(
            new BookEvent.Replaced("SPY", "alice", first, 6, 102L, true),
            new BookEvent.Matched("SPY", 0, pq(102, 3), BUY, new BookEvent.MatchedOrder("carol", second + 1, 0), new BookEvent.MatchedOrder("alice", first, 3)),
            new BookEvent.Opened("SPY", "alice", first, new Order(BUY, pq(102, 3))),
            new BookEvent.LevelChanged("SPY", BUY, 100, 5, pq(102, 3), null),
            new BookEvent.LevelChanged("SPY", SELL, 102, 0, pq(102, 3), null),
            new BookEvent.LevelChanged("SPY", BUY, 102, 3, pq(102, 3), null)), events);
    }

    @Test
    void replacingWithOnlyLessQtyKeepsThePriority() {
        long first = submit("alice", BUY, 100, 5);
        submit("bob", BUY, 100, 5);

        assertNull(book.replace("alice", first, 2L, 100L, NOW).rejection());
        assertEquals(new BookEvent.Reduced("SPY", "alice", first, 2, true), events.getFirst());
        assertEquals(first, book.restingOrders().getFirst().orderId());

        // Nothing changes
        assertNull(book.replace("alice", first, 2L, null, NOW).rejection());
        assertEquals(List.of(), events);
    }

    @Test
    void aRejectedReplaceChangesNothing() {
        submit("alice", 50, new Order(BUY, 5, 100L, false, true, 0, null, null));
        submit("bob", SELL, 102, 3);

        assertEquals(RejectReason.WOULD_TAKE, book.replace("alice", 50, null, 102L, NOW).rejection());
        assertEquals(List.of(new BookEvent.ReplaceRejected("SPY", "alice", 50, null, 102L, RejectReason.WOULD_TAKE)), events);
        assertEquals(RejectReason.INVALID_QTY, book.replace("alice", 50, 0L, 99L, NOW).rejection());
        assertEquals(RejectReason.UNKNOWN_ORDER, book.replace("bob", 50, 1L, null, NOW).rejection());
        book.setPaused(true);
        assertEquals(RejectReason.SYMBOL_PAUSED, book.replace("alice", 50, null, 99L, NOW).rejection());
        assertEquals(pq(100, 5), book.top(BUY));
        // Less qty is not a new order
        assertNull(book.replace("alice", 50, 4L, null, NOW).rejection());
    }
}
