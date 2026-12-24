package mandatum;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

// price: the worst it accepts, null for any.
// canTake: whether it can trade with the orders on the book when it enters.
// canMake: whether what is left then stays on the book; otherwise it is canceled.
// minFill: how much has to trade when it enters, at least; otherwise all of it is rejected.
// expiresAt: when it is canceled if it is still open, null for never.
// trigger: what it waits for before it enters, out of the book; null to enter right away.
public record Order(
    Side side,
    long qty,
    Long price,
    boolean canTake,
    boolean canMake,
    long minFill,
    Instant expiresAt,
    Trigger trigger
) {
    private static final Instant MAX_EXPIRY = Instant.parse("9999-12-31T00:00:00Z");

    public Order {
        Objects.requireNonNull(side, "side");
        if (qty <= 0) throw new IllegalArgumentException("qty must be > 0: " + qty);
        if (price != null && price <= 0) throw new IllegalArgumentException("price must be > 0: " + price);
        if (minFill < 0 || minFill > qty) throw new IllegalArgumentException("minFill must be from 0 to the qty: " + minFill);
        if (!canTake && !canMake) throw new IllegalArgumentException("canTake and canMake cannot both be false");
        if (canMake && price == null) throw new IllegalArgumentException("price is required unless canMake is false");
        if (!canTake && minFill > 0) throw new IllegalArgumentException("minFill requires canTake");
        if (expiresAt != null) {
            if (!canMake && trigger == null) throw new IllegalArgumentException("expiresAt requires canMake or a trigger");
            if (expiresAt.isAfter(MAX_EXPIRY)) throw new IllegalArgumentException("expiresAt is too far: " + expiresAt);
            expiresAt = expiresAt.truncatedTo(ChronoUnit.MICROS);
        }
    }

    // Trades what it can, and the rest stays on the book
    public Order(Side side, PriceQty limit) {
        this(side, limit.qty(), limit.price(), true, true, 0, null, null);
    }

    // Whether it would trade with an order at that price
    public boolean accepts(long other) {
        return price == null || (side == Side.BUY ? other <= price : other >= price);
    }
}
