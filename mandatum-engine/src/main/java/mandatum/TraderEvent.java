package mandatum;

public sealed interface TraderEvent {
    String symbol();

    long orderId();

    // An open order, sent as snapshot on subscribe. It has its current terms: the qty is what is left, and there is no
    // minFill nor trigger once it is on the book
    public record Open(
        String symbol,
        long orderId,
        Order order
    ) implements TraderEvent {
    }

    public record Submitted(
        String symbol,
        long orderId,
        Order order
    ) implements TraderEvent {
    }

    public record Filled(
        String symbol,
        long orderId,
        long tradeId,
        PriceQty fill,
        long remaining
    ) implements TraderEvent {
    }

    public record Reduced(
        String symbol,
        long orderId,
        long remaining
    ) implements TraderEvent {
    }

    // Its trigger fired, so it entered
    public record Triggered(
        String symbol,
        long orderId
    ) implements TraderEvent {
    }

    // price: null for any
    public record Replaced(
        String symbol,
        long orderId,
        long remaining,
        Long price
    ) implements TraderEvent {
    }

    public record Canceled(
        String symbol,
        long orderId,
        long remaining,
        CancelReason reason
    ) implements TraderEvent {
    }

    public record Rejected(
        String symbol,
        long orderId,
        Order order,
        RejectReason reason
    ) implements TraderEvent {
    }

    public record CancelRejected(
        String symbol,
        long orderId,
        RejectReason reason
    ) implements TraderEvent {
    }

    public record ReduceRejected(
        String symbol,
        long orderId,
        long newQty,
        RejectReason reason
    ) implements TraderEvent {
    }

    // newQty and newPrice: null for what was not asked to change
    public record ReplaceRejected(
        String symbol,
        long orderId,
        Long newQty,
        Long newPrice,
        RejectReason reason
    ) implements TraderEvent {
    }
}
