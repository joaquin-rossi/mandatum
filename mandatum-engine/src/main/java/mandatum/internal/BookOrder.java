package mandatum.internal;

import java.time.Instant;

import mandatum.Order;
import mandatum.Side;

import lombok.Getter;
import lombok.Setter;

// An open order: on the book, or waiting for its trigger
@Getter
class BookOrder {
    private final String owner;
    private final long orderId;
    private final Order order;
    @Setter
    private long remaining;

    BookOrder(String owner, long orderId, Order order) {
        this.owner = owner;
        this.orderId = orderId;
        this.order = order;
        remaining = order.qty();
    }

    Side getSide() {
        return order.side();
    }

    // Only those that wait may have none
    long getPrice() {
        return order.price();
    }

    Instant getExpiresAt() {
        return order.expiresAt();
    }

    boolean isWaiting() {
        return order.trigger() != null;
    }

    Order terms() {
        return terms(remaining, order.price());
    }

    Order terms(long qty, Long price) {
        return new Order(order.side(), qty, price, order.canTake(), order.canMake(), order.minFill(), order.expiresAt(), order.trigger());
    }

    // What matters once it is on the book
    static Order resting(Order o, long qty) {
        return new Order(o.side(), qty, o.price(), o.canTake(), true, 0, o.expiresAt(), null);
    }

    static Order entering(Order o) {
        return new Order(o.side(), o.qty(), o.price(), o.canTake(), o.canMake(), o.minFill(), o.canMake() ? o.expiresAt() : null, null);
    }
}
