package mandatum;

import java.time.Instant;

public sealed interface SymbolEvent {
    String symbol();

    public record Trade(
        String symbol,
        long tradeId,
        PriceQty fill,
        Side aggressorSide,
        Instant time
    ) implements SymbolEvent {
    }

    // bid / ask are null when that side of the book is empty
    public record TopOfBook(
        String symbol,
        PriceQty bid,
        PriceQty ask
    ) implements SymbolEvent {
    }

    // qty 0 means the level was removed
    public record LevelUpdated(
        String symbol,
        Side side,
        long price,
        long qty
    ) implements SymbolEvent {
    }

    public record OrderAdded(
        String symbol,
        long orderId,
        Side side,
        PriceQty order
    ) implements SymbolEvent {
    }

    public record OrderExecuted(
        String symbol,
        long orderId,
        long tradeId,
        PriceQty fill,
        long remaining
    ) implements SymbolEvent {
    }

    public record OrderModified(
        String symbol,
        long orderId,
        long qty
    ) implements SymbolEvent {
    }

    public record OrderDeleted(
        String symbol,
        long orderId
    ) implements SymbolEvent {
    }
}
