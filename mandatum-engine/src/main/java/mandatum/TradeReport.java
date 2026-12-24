package mandatum;

import java.time.Instant;

// A trade with both participants, for the settlement
public record TradeReport(
    long tradeId,
    Instant time,
    String symbol,
    PriceQty fill,
    Side takerSide,
    String buyer,
    long buyOrderId,
    String seller,
    long sellOrderId
) {
}
