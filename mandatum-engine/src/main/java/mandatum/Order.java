package mandatum;

import java.util.Objects;

public record Order(
    Side side,
    PriceQty limit
) {
    public Order {
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(limit, "limit");
    }
}
