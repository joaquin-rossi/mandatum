package mandatum.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import mandatum.Order;
import mandatum.OrderDetails;
import mandatum.OrderDetails.Status;
import mandatum.PriceQty;
import mandatum.TraderEvent;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

// What happened to one order, built from its events. Written by one thread and read by any other.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class OrderHistory {
    private final String participant;
    private final long orderId;
    private final String symbol;
    private final Order order;
    private final List<OrderDetails.Change> changes = new ArrayList<>();
    private Status status = Status.OPEN;
    private long filled;
    private long remaining;

    // Only the events that give an order its id start a history
    static Optional<OrderHistory> startedBy(String participant, TraderEvent event) {
        return switch (event) {
            case TraderEvent.Submitted e -> Optional.of(new OrderHistory(participant, e.orderId(), e.symbol(), e.order()));
            case TraderEvent.Rejected e -> Optional.of(new OrderHistory(participant, e.orderId(), e.symbol(), e.order()));
            default -> Optional.empty();
        };
    }

    boolean belongsTo(String participant) {
        return this.participant.equals(participant);
    }

    // A rejected cancel or reduce may name an unknown order, someone else's or another symbol's
    boolean includes(String participant, TraderEvent event) {
        return belongsTo(participant) && orderId == event.orderId() && symbol.equals(event.symbol());
    }

    synchronized void add(Instant time, TraderEvent event) {
        changes.add(new OrderDetails.Change(time, event));
        switch (event) {
            case TraderEvent.Submitted e -> remaining = e.order().limit().qty();
            case TraderEvent.Filled e -> {
                filled += e.fill().qty();
                remaining = e.remaining();
                if (remaining == 0) status = Status.FILLED;
            }
            case TraderEvent.Reduced e -> remaining = e.remaining();
            case TraderEvent.Canceled e -> {
                remaining = 0;
                status = Status.CANCELED;
            }
            case TraderEvent.Rejected e -> status = Status.REJECTED;
            default -> {}
        }
    }

    synchronized Optional<TraderEvent.Open> open() {
        if (status != Status.OPEN) return Optional.empty();
        return Optional.of(new TraderEvent.Open(symbol, orderId, order.side(), new PriceQty(order.limit().price(), remaining)));
    }

    synchronized OrderDetails details() {
        return new OrderDetails(orderId, symbol, order, status, filled, remaining, List.copyOf(changes));
    }
}
