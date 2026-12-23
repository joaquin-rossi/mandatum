package mandatum;

import java.time.Instant;
import java.util.List;

public record OrderDetails(
    long orderId,
    String symbol,
    Order order,
    Status status,
    long filled,
    long remaining,
    List<Change> changes
) {
    public enum Status {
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
