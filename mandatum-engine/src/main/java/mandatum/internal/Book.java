package mandatum.internal;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;

import mandatum.CancelReason;
import mandatum.Order;
import mandatum.PriceQty;
import mandatum.RejectReason;
import mandatum.Side;

import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
class Book {
    // The operation is done in the book, but it must not be confirmed until it is recorded
    record Result(boolean ok, CompletableFuture<Void> recorded) {}
    // rejection: null when it was accepted
    record Submission(RejectReason rejection, long filled, List<Long> selfTrades, CompletableFuture<Void> recorded) {}

    record Cancellation(List<Long> orderIds, CompletableFuture<Void> recorded) {}

    private record Place(Side side, long price) {}

    // What an operation leads to, including the orders whose triggers it fires
    @RequiredArgsConstructor
    private static class Operation {
        // The order it is about, null if they are several
        final Long orderId;
        final List<BookEvent> events = new ArrayList<>();
        final Set<Place> touched = new LinkedHashSet<>();
        final Queue<BookOrder> fired = new ArrayDeque<>();
        final List<Long> selfTrades = new ArrayList<>();
        long filled;
    }

    private final String symbol;
    private final LongSupplier tradeIds;
    private final BooleanSupplier exchangePaused;
    // Gets the events of each operation together; the result completes when they are recorded
    private final Function<List<BookEvent>, CompletableFuture<Void>> listener;

    private final TreeMap<Long, BookLevel> bids = new TreeMap<>(Comparator.reverseOrder());
    private final TreeMap<Long, BookLevel> asks = new TreeMap<>();
    // Also those that wait
    private final Map<Long, BookOrder> orders = new HashMap<>();
    private final TreeSet<BookOrder> expiring = new TreeSet<>(Comparator.comparing(BookOrder::getExpiresAt).thenComparingLong(BookOrder::getOrderId));
    // The first one is the next to fire when the price goes up, and when it goes down
    private final TreeSet<BookOrder> waitingAbove = new TreeSet<>(Comparator.<BookOrder, Long>comparing(o -> o.getOrder().trigger().above()).thenComparingLong(BookOrder::getOrderId));
    private final TreeSet<BookOrder> waitingBelow = new TreeSet<>(Comparator.<BookOrder, Long>comparing(o -> o.getOrder().trigger().below(), Comparator.reverseOrder())
        .thenComparingLong(BookOrder::getOrderId));
    // Null until it trades
    private Long lastPrice;
    private boolean paused;

    public synchronized Submission submit(String owner, long orderId, Order order, Instant now) {
        expire(now);
        var rejection = rejection(owner, order, now);
        if (rejection != null) {
            return new Submission(rejection, 0, List.of(), listener.apply(List.of(new BookEvent.Rejected(symbol, owner, orderId, order, rejection))));
        }

        var operation = new Operation(orderId);
        operation.events.add(new BookEvent.Submitted(symbol, owner, orderId, order));
        if (order.trigger() == null) enter(operation, owner, orderId, order);
        else open(operation, new BookOrder(owner, orderId, order));
        if (lastPrice != null) fire(operation, lastPrice);
        return finish(operation);
    }

    // If only the qty changes and is lower it keeps its place; otherwise it enters again
    public synchronized Submission replace(String owner, long orderId, Long newQty, Long newPrice, Instant now) {
        expire(now);
        var order = orders.get(orderId);
        if (order == null || !order.getOwner().equals(owner)) return rejectReplace(owner, orderId, newQty, newPrice, RejectReason.UNKNOWN_ORDER);

        long qty = newQty == null ? order.getRemaining() : newQty;
        var price = newPrice == null ? order.getOrder().price() : newPrice;
        if (qty < Math.max(1, order.getOrder().minFill())) return rejectReplace(owner, orderId, newQty, newPrice, RejectReason.INVALID_QTY);
        if (Objects.equals(price, order.getOrder().price()) && qty <= order.getRemaining()) {
            var reduced = qty == order.getRemaining() ? listener.apply(List.of()) : reduce(order, qty);
            return new Submission(null, 0, List.of(), reduced);
        }
        var pause = pause();
        if (pause != null) return rejectReplace(owner, orderId, newQty, newPrice, pause);
        var terms = order.terms(qty, price);
        if (!order.isWaiting() && wouldTake(terms)) return rejectReplace(owner, orderId, newQty, newPrice, RejectReason.WOULD_TAKE);

        var operation = new Operation(orderId);
        remove(operation, order);
        operation.events.add(new BookEvent.Replaced(symbol, owner, orderId, qty, price, !order.isWaiting()));
        if (order.isWaiting()) open(operation, new BookOrder(owner, orderId, terms));
        else enter(operation, owner, orderId, terms);
        return finish(operation);
    }

    // Null if it is accepted
    private RejectReason rejection(String owner, Order order, Instant now) {
        var pause = pause();
        if (pause != null) return pause;
        if (order.expiresAt() != null && !order.expiresAt().isAfter(now)) return RejectReason.EXPIRED;
        if (order.trigger() != null) return null;
        if (wouldTake(order)) return RejectReason.WOULD_TAKE;
        return fillsMinimum(owner, order) ? null : RejectReason.MIN_FILL;
    }

    // Null if orders can enter
    private RejectReason pause() {
        return exchangePaused.getAsBoolean() ? RejectReason.EXCHANGE_PAUSED : paused ? RejectReason.SYMBOL_PAUSED : null;
    }

    private Submission rejectReplace(String owner, long orderId, Long newQty, Long newPrice, RejectReason reason) {
        return new Submission(reason, 0, List.of(), listener.apply(List.of(new BookEvent.ReplaceRejected(symbol, owner, orderId, newQty, newPrice, reason))));
    }

    // Trades what it can, and leaves the rest on the book or cancels it
    private void enter(Operation operation, String owner, long orderId, Order order) {
        var side = order.side();
        long qty = order.qty();
        var opposite = opposite(side);

        // A participant never trades with themselves: their older order is canceled instead, and the matching goes on
        while (qty > 0 && !opposite.isEmpty()) {
            var best = opposite.firstEntry();
            long bestPrice = best.getKey();
            BookLevel level = best.getValue();

            if (!order.accepts(bestPrice)) break;

            BookOrder bookOrder = level.first();
            operation.touched.add(new Place(bookOrder.getSide(), bestPrice));
            if (bookOrder.getOwner().equals(owner)) {
                remove(bookOrder);
                if (isAbout(operation, orderId)) operation.selfTrades.add(bookOrder.getOrderId());
                operation.events.add(canceled(bookOrder, CancelReason.SELF_TRADE));
                continue;
            }

            long traded = Math.min(qty, bookOrder.getRemaining());

            level.decrease(bookOrder, traded);
            qty -= traded;
            operation.events.add(new BookEvent.Matched(
                symbol,
                tradeIds.getAsLong(),
                new PriceQty(bestPrice, traded),
                side,
                new BookEvent.MatchedOrder(bookOrder.getOwner(), bookOrder.getOrderId(), bookOrder.getRemaining()),
                new BookEvent.MatchedOrder(owner, orderId, qty)
            ));

            if (bookOrder.getRemaining() == 0) remove(bookOrder);
            lastPrice = bestPrice;
            fire(operation, bestPrice);
        }

        if (isAbout(operation, orderId)) operation.filled = order.qty() - qty;
        if (qty > 0 && order.canMake()) {
            open(operation, new BookOrder(owner, orderId, BookOrder.resting(order, qty)));
        } else if (qty > 0) {
            operation.events.add(new BookEvent.Canceled(symbol, owner, orderId, qty, CancelReason.CANNOT_MAKE, false));
        }
    }

    private static boolean isAbout(Operation operation, long orderId) {
        return operation.orderId != null && operation.orderId == orderId;
    }

    private void open(Operation operation, BookOrder order) {
        add(order);
        operation.events.add(new BookEvent.Opened(symbol, order.getOwner(), order.getOrderId(), order.terms()));
        if (!order.isWaiting()) operation.touched.add(new Place(order.getSide(), order.getPrice()));
    }

    // Those that a trade at that price fires. They enter after the order that is trading
    private void fire(Operation operation, long price) {
        for (var waiting : List.of(waitingAbove, waitingBelow)) {
            while (!waiting.isEmpty() && waiting.first().getOrder().trigger().firedBy(price)) {
                var order = waiting.first();
                remove(order);
                operation.fired.add(order);
            }
        }
    }

    private Submission finish(Operation operation) {
        while (!operation.fired.isEmpty()) {
            var fired = operation.fired.remove();
            var order = BookOrder.entering(fired.terms());
            operation.events.add(new BookEvent.Triggered(symbol, fired.getOwner(), fired.getOrderId()));
            var reason = wouldTake(order) ? CancelReason.WOULD_TAKE : fillsMinimum(fired.getOwner(), order) ? null : CancelReason.MIN_FILL;
            if (reason == null) enter(operation, fired.getOwner(), fired.getOrderId(), order);
            else operation.events.add(new BookEvent.Canceled(symbol, fired.getOwner(), fired.getOrderId(), order.qty(), reason, false));
        }
        for (var place : operation.touched) operation.events.add(levelChanged(place));
        return new Submission(null, operation.filled, operation.selfTrades, listener.apply(operation.events));
    }

    // Although it cannot
    private boolean wouldTake(Order order) {
        var opposite = opposite(order.side());
        return !order.canTake() && !opposite.isEmpty() && order.accepts(opposite.firstKey());
    }

    // The owner's orders do not count, as they would be canceled instead of traded with
    private boolean fillsMinimum(String owner, Order order) {
        long missing = order.minFill();
        if (missing == 0) return true;
        for (var level : opposite(order.side()).entrySet()) {
            if (!order.accepts(level.getKey())) return false;
            for (var o : level.getValue().orders()) {
                if (!o.getOwner().equals(owner)) missing -= o.getRemaining();
                if (missing <= 0) return true;
            }
        }
        return false;
    }

    // Cancels the orders whose time has come
    public synchronized List<CompletableFuture<Void>> expire(Instant now) {
        var recorded = new ArrayList<CompletableFuture<Void>>();
        while (!expiring.isEmpty() && !expiring.first().getExpiresAt().isAfter(now)) {
            recorded.add(cancel(List.of(expiring.first()), CancelReason.EXPIRED));
        }
        return recorded;
    }

    public synchronized Result cancel(String owner, long orderId, CancelReason reason) {
        BookOrder order = orders.get(orderId);
        if (order == null || !order.getOwner().equals(owner)) {
            // It is only told to the owner, who did not ask for it
            if (reason != CancelReason.REQUESTED) return new Result(false, listener.apply(List.of()));
            return new Result(false, listener.apply(List.of(new BookEvent.CancelRejected(symbol, owner, orderId, RejectReason.UNKNOWN_ORDER))));
        }
        return new Result(true, cancel(List.of(order), reason));
    }

    // As one operation
    public synchronized Cancellation cancelAll(String owner, CancelReason reason) {
        return cancelAll(ordersOf(owner), reason);
    }

    // Those of every participant
    public synchronized Cancellation clear(CancelReason reason) {
        return cancelAll(orders.values().stream().sorted(Comparator.comparingLong(BookOrder::getOrderId)).toList(), reason);
    }

    private Cancellation cancelAll(List<BookOrder> canceled, CancelReason reason) {
        return new Cancellation(canceled.stream().map(BookOrder::getOrderId).toList(), cancel(canceled, reason));
    }

    private CompletableFuture<Void> cancel(List<BookOrder> canceled, CancelReason reason) {
        var operation = new Operation(null);
        for (var order : canceled) {
            remove(operation, order);
            operation.events.add(canceled(order, reason));
        }
        return finish(operation).recorded();
    }

    private BookEvent.Canceled canceled(BookOrder order, CancelReason reason) {
        return new BookEvent.Canceled(symbol, order.getOwner(), order.getOrderId(), order.getRemaining(), reason, !order.isWaiting());
    }

    public synchronized Result reduce(String owner, long orderId, long newQty) {
        BookOrder order = orders.get(orderId);
        if (order == null || !order.getOwner().equals(owner)) {
            return new Result(false, listener.apply(List.of(new BookEvent.ReduceRejected(symbol, owner, orderId, newQty, RejectReason.UNKNOWN_ORDER))));
        }
        if (newQty < Math.max(1, order.getOrder().minFill()) || newQty >= order.getRemaining()) {
            return new Result(false, listener.apply(List.of(new BookEvent.ReduceRejected(symbol, owner, orderId, newQty, RejectReason.INVALID_QTY))));
        }
        return new Result(true, reduce(order, newQty));
    }

    private CompletableFuture<Void> reduce(BookOrder order, long newQty) {
        var operation = new Operation(order.getOrderId());
        operation.events.add(new BookEvent.Reduced(symbol, order.getOwner(), order.getOrderId(), newQty, !order.isWaiting()));
        if (order.isWaiting()) {
            order.setRemaining(newQty);
        } else {
            sideOf(order.getSide()).get(order.getPrice()).decrease(order, order.getRemaining() - newQty);
            operation.touched.add(new Place(order.getSide(), order.getPrice()));
        }
        return finish(operation).recorded();
    }

    // After a restart, without notifying it. They have to be in the order they were opened, to keep the priority
    public synchronized void restore(BookEvent.Opened e) {
        add(new BookOrder(e.participant(), e.orderId(), e.order()));
    }

    // Null if it never traded
    public synchronized void restore(Long lastPrice) {
        this.lastPrice = lastPrice;
    }

    public synchronized boolean isPaused() {
        return paused;
    }

    public synchronized void setPaused(boolean paused) {
        this.paused = paused;
    }

    public String symbol() {
        return symbol;
    }

    public synchronized PriceQty top(Side side) {
        var best = sideOf(side).firstEntry();
        return best == null ? null : new PriceQty(best.getKey(), best.getValue().totalQty());
    }

    public synchronized List<PriceQty> depth(Side side) {
        var levels = new ArrayList<PriceQty>();
        for (var e : sideOf(side).entrySet()) {
            levels.add(new PriceQty(e.getKey(), e.getValue().totalQty()));
        }
        return levels;
    }

    // By priority
    public synchronized List<BookEvent.Opened> restingOrders() {
        var resting = new ArrayList<BookEvent.Opened>();
        for (var side : Side.values()) {
            for (var level : sideOf(side).values()) {
                for (var o : level.orders()) resting.add(opened(o));
            }
        }
        return resting;
    }

    // Also those that wait, oldest first
    public synchronized List<BookEvent.Opened> openOrders(String owner) {
        return ordersOf(owner).stream().map(this::opened).toList();
    }

    private List<BookOrder> ordersOf(String owner) {
        return orders.values().stream().filter(o -> o.getOwner().equals(owner)).sorted(Comparator.comparingLong(BookOrder::getOrderId)).toList();
    }

    private BookEvent.Opened opened(BookOrder o) {
        return new BookEvent.Opened(symbol, o.getOwner(), o.getOrderId(), o.terms());
    }

    private BookEvent.LevelChanged levelChanged(Place place) {
        var level = sideOf(place.side()).get(place.price());
        long qty = level == null ? 0 : level.totalQty();
        return new BookEvent.LevelChanged(symbol, place.side(), place.price(), qty, top(Side.BUY), top(Side.SELL));
    }

    private void add(BookOrder order) {
        if (order.isWaiting()) waitingWith(order).add(order);
        else sideOf(order.getSide()).computeIfAbsent(order.getPrice(), p -> new BookLevel()).add(order);
        orders.put(order.getOrderId(), order);
        if (order.getExpiresAt() != null) expiring.add(order);
    }

    private void remove(Operation operation, BookOrder order) {
        remove(order);
        if (!order.isWaiting()) operation.touched.add(new Place(order.getSide(), order.getPrice()));
    }

    private void remove(BookOrder order) {
        orders.remove(order.getOrderId());
        if (order.getExpiresAt() != null) expiring.remove(order);
        if (order.isWaiting()) {
            waitingWith(order).remove(order);
            return;
        }
        var levels = sideOf(order.getSide());
        BookLevel level = levels.get(order.getPrice());
        level.remove(order);
        if (level.isEmpty()) levels.remove(order.getPrice());
    }

    private TreeSet<BookOrder> waitingWith(BookOrder order) {
        return order.getOrder().trigger().above() != null ? waitingAbove : waitingBelow;
    }

    private TreeMap<Long, BookLevel> sideOf(Side side) {
        return side == Side.BUY ? bids : asks;
    }

    private TreeMap<Long, BookLevel> opposite(Side side) {
        return side == Side.BUY ? asks : bids;
    }
}
