package mandatum;

import java.time.Instant;

// A trade as one of its participants sees it. taker: whether it was their order that made it happen
public record OwnTrade(
    long tradeId,
    Instant time,
    String symbol,
    long orderId,
    Side side,
    PriceQty fill,
    boolean taker
) {
}
