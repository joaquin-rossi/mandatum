package mandatum.server.controller;

import java.time.Instant;
import java.util.Objects;

import mandatum.Order;
import mandatum.Side;

// Only the symbol, the side, the qty and the price are required, and the price not if canMake is false: a missing
// price is not taken as any price, unless what does not trade is canceled
record OrderRequest(String symbol, Side side, Long qty, Long price, Boolean canTake, Boolean canMake, Long minFill, Instant expiresAt) {
    Order order() {
        return new Order(side, Objects.requireNonNull(qty, "qty"), price, canTake == null || canTake, canMake == null || canMake, minFill == null ? 0 : minFill, expiresAt);
    }
}
