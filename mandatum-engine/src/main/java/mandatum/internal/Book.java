package mandatum.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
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
    record Submission(RejectReason rejection, List<Long> selfTrades, CompletableFuture<Void> recorded) {}

    record Cancellation(List<Long> orderIds, CompletableFuture<Void> recorded) {}

    private final String symbol;
    private final LongSupplier tradeIds;
    // Gets the events of each operation together; the result completes when they are recorded
    private final Function<List<BookEvent>, CompletableFuture<Void>> listener;

    private final TreeMap<Long, BookLevel> bids = new TreeMap<>(Comparator.reverseOrder());
    private final TreeMap<Long, BookLevel> asks = new TreeMap<>();
    private final Map<Long, BookOrder> orders = new HashMap<>();
    private boolean paused;

    public synchronized Submission submit(String owner, long orderId, Order order) {
        if (paused) {
            return new Submission(RejectReason.SYMBOL_PAUSED, List.of(),
                listener.apply(List.of(new BookEvent.Rejected(symbol, owner, orderId, order, RejectReason.SYMBOL_PAUSED))));
        }

        var side = order.side();
        var price = order.limit().price();
        var qty = order.limit().qty();

        var oppositeSide = side == Side.BUY ? Side.SELL : Side.BUY;
        var opposite = sideOf(oppositeSide);
        var events = new ArrayList<BookEvent>();
        events.add(new BookEvent.Submitted(symbol, owner, orderId, order));
        var selfTrades = new ArrayList<Long>();
        var touchedPrices = new LinkedHashSet<Long>();

        // A participant never trades with themselves: their older order is canceled instead, and the matching goes on
        while (qty > 0 && !opposite.isEmpty()) {
            var best = opposite.firstEntry();
            long bestPrice = best.getKey();
            BookLevel level = best.getValue();

            boolean crosses = side == Side.BUY ? bestPrice <= price
                                               : bestPrice >= price;
            if (!crosses) break;

            BookOrder bookOrder = level.first();
            touchedPrices.add(bestPrice);
            if (bookOrder.getOwner().equals(owner)) {
                remove(bookOrder);
                selfTrades.add(bookOrder.getOrderId());
                events.add(new BookEvent.Canceled(symbol, owner, bookOrder.getOrderId(), bookOrder.getRemaining(), CancelReason.SELF_TRADE));
                continue;
            }

            long traded = Math.min(qty, bookOrder.getRemaining());

            level.decrease(bookOrder, traded);
            qty -= traded;
            events.add(new BookEvent.Matched(
                symbol,
                tradeIds.getAsLong(),
                new PriceQty(bestPrice, traded),
                side,
                new BookEvent.MatchedOrder(bookOrder.getOwner(), bookOrder.getOrderId(), bookOrder.getRemaining()),
                new BookEvent.MatchedOrder(owner, orderId, qty)
            ));

            if (bookOrder.getRemaining() == 0) remove(bookOrder);
        }

        BookEvent.Rested rested = null;
        if (qty > 0) {
            add(new BookOrder(owner, orderId, side, price, qty));
            rested = new BookEvent.Rested(symbol, owner, orderId, side, new PriceQty(price, qty));
        }

        if (rested != null) {
            events.add(rested);
        }
        for (var p : touchedPrices) {
            events.add(levelChanged(oppositeSide, p));
        }
        if (rested != null) {
            events.add(levelChanged(side, price));
        }
        return new Submission(null, selfTrades, listener.apply(events));
    }

    public synchronized Result cancel(String owner, long orderId) {
        BookOrder order = orders.get(orderId);
        if (order == null || !order.getOwner().equals(owner)) {
            return new Result(false, listener.apply(List.of(new BookEvent.CancelRejected(symbol, owner, orderId, RejectReason.UNKNOWN_ORDER))));
        }

        remove(order);
        return new Result(true, listener.apply(List.of(
            new BookEvent.Canceled(symbol, owner, orderId, order.getRemaining(), CancelReason.REQUESTED),
            levelChanged(order.getSide(), order.getPrice()))));
    }

    // As one operation
    public synchronized Cancellation cancelAll(String owner) {
        record Place(Side side, long price) {}

        var own = orders.values().stream().filter(o -> o.getOwner().equals(owner)).sorted(Comparator.comparingLong(BookOrder::getOrderId)).toList();
        var events = new ArrayList<BookEvent>();
        for (var order : own) {
            remove(order);
            events.add(new BookEvent.Canceled(symbol, owner, order.getOrderId(), order.getRemaining(), CancelReason.REQUESTED));
        }
        own.stream().map(o -> new Place(o.getSide(), o.getPrice())).distinct().forEach(p -> events.add(levelChanged(p.side(), p.price())));
        return new Cancellation(own.stream().map(BookOrder::getOrderId).toList(), listener.apply(events));
    }

    public synchronized Result reduce(String owner, long orderId, long newQty) {
        BookOrder order = orders.get(orderId);
        if (order == null || !order.getOwner().equals(owner)) {
            return new Result(false, listener.apply(List.of(new BookEvent.ReduceRejected(symbol, owner, orderId, newQty, RejectReason.UNKNOWN_ORDER))));
        }
        if (newQty <= 0 || newQty >= order.getRemaining()) {
            return new Result(false, listener.apply(List.of(new BookEvent.ReduceRejected(symbol, owner, orderId, newQty, RejectReason.INVALID_QTY))));
        }

        sideOf(order.getSide()).get(order.getPrice()).decrease(order, order.getRemaining() - newQty);
        return new Result(true, listener.apply(List.of(
            new BookEvent.Reduced(symbol, owner, orderId, newQty),
            levelChanged(order.getSide(), order.getPrice()))));
    }

    // Puts back an order that was on the book, without notifying it. In their original order, to keep the priority
    public synchronized void restore(BookEvent.Rested e) {
        add(new BookOrder(e.participant(), e.orderId(), e.side(), e.order().price(), e.order().qty()));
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

    public synchronized List<BookEvent.Rested> restingOrders() {
        var resting = new ArrayList<BookEvent.Rested>();
        for (var side : Side.values()) {
            for (var level : sideOf(side).values()) {
                for (var o : level.orders()) {
                    resting.add(new BookEvent.Rested(symbol, o.getOwner(), o.getOrderId(), o.getSide(), new PriceQty(o.getPrice(), o.getRemaining())));
                }
            }
        }
        return resting;
    }

    private BookEvent.LevelChanged levelChanged(Side side, long price) {
        var level = sideOf(side).get(price);
        long qty = level == null ? 0 : level.totalQty();
        return new BookEvent.LevelChanged(symbol, side, price, qty, top(Side.BUY), top(Side.SELL));
    }

    private void add(BookOrder order) {
        sideOf(order.getSide()).computeIfAbsent(order.getPrice(), p -> new BookLevel()).add(order);
        orders.put(order.getOrderId(), order);
    }

    private void remove(BookOrder order) {
        orders.remove(order.getOrderId());
        var levels = sideOf(order.getSide());
        BookLevel level = levels.get(order.getPrice());
        level.remove(order);
        if (level.isEmpty()) levels.remove(order.getPrice());
    }

    private TreeMap<Long, BookLevel> sideOf(Side side) {
        return side == Side.BUY ? bids : asks;
    }
}
