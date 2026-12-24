package mandatum.internal;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import mandatum.CancelReason;
import mandatum.Order;

import lombok.RequiredArgsConstructor;

// Brings the state up to date with events of the history, finding out what is not recorded there: the orders that stay open
@RequiredArgsConstructor
class Recovery {
    interface Applier {
        void apply(Journal.Entry entry) throws SQLException;
    }

    private final StateTables tables;
    // To the state tables too
    private final Applier applier;
    // The order that is trading, null if there is none
    private BookEvent.Opened entering;
    private long left;
    private Instant enteringAt;

    void apply(List<Recorded> events) throws SQLException {
        for (var r : events) {
            if (entering != null && !isPartOfEntering(r.event())) enterEnded();
            var entered = switch (r.event()) {
                case BookEvent.Submitted e -> new BookEvent.Opened(e.symbol(), e.participant(), e.orderId(), e.order());
                case BookEvent.Triggered e -> {
                    var waiting = tables.order(e.orderId());
                    yield withOrder(waiting, BookOrder.entering(waiting.order()));
                }
                case BookEvent.Replaced e -> {
                    var before = tables.order(e.orderId());
                    var o = before.order();
                    yield withOrder(before, new Order(o.side(), e.remaining(), e.price(), o.canTake(), o.canMake(), o.minFill(), o.expiresAt(), o.trigger()));
                }
                default -> null;
            };
            apply(r.time(), r.event());
            if (entered != null && entered.order().trigger() != null) {
                apply(r.time(), entered);
            } else if (entered != null) {
                entering = entered;
                left = entered.order().qty();
                enteringAt = r.time();
            } else if (entering != null) {
                trade(r.event());
            }
        }
        if (entering != null) enterEnded();
    }

    private boolean isPartOfEntering(BookEvent event) {
        return switch (event) {
            case BookEvent.Matched e -> e.taker().orderId() == entering.orderId();
            case BookEvent.Canceled e -> e.reason() == CancelReason.SELF_TRADE || e.orderId() == entering.orderId();
            default -> false;
        };
    }

    private void trade(BookEvent event) {
        if (event instanceof BookEvent.Matched e) left = e.taker().remaining();
        if (event instanceof BookEvent.Canceled e && e.orderId() == entering.orderId()) left = 0;
    }

    private void enterEnded() throws SQLException {
        if (left > 0) apply(enteringAt, withOrder(entering, BookOrder.resting(entering.order(), left)));
        entering = null;
    }

    private void apply(Instant time, BookEvent event) throws SQLException {
        applier.apply(new Journal.Entry(time, null, List.of(event)));
    }

    private static BookEvent.Opened withOrder(BookEvent.Opened opened, Order order) {
        return new BookEvent.Opened(opened.symbol(), opened.participant(), opened.orderId(), order);
    }
}
