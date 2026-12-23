package mandatum;

public sealed interface TraderEvent {
    String symbol();

    long orderId();

    // An order still on the book, sent as snapshot on subscribe; order.qty() is the remaining qty
    public record Open(
        String symbol,
        long orderId,
        Side side,
        PriceQty order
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
}
