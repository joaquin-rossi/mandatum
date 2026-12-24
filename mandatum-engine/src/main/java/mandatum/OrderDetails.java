package mandatum;

import java.time.Instant;
import java.util.List;

// order: as it was sent; price: the current one, null for any
public record OrderDetails(
    long orderId,
    String symbol,
    Order order,
    Status status,
    long filled,
    long remaining,
    Long price,
    List<Change> changes
) {
    public enum Status {
        // For its trigger
        WAITING,
        OPEN,
        FILLED,
        CANCELED,
        REJECTED
    }

    // The ids increase, in every order and symbol
    public record Change(
        long id,
        Instant time,
        TraderEvent event
    ) {
    }
}
