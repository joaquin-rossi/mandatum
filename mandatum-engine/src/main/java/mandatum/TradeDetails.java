package mandatum;

import java.time.Instant;
import java.util.List;

public record TradeDetails(
    long tradeId,
    String symbol,
    PriceQty fill,
    Side takerSide,
    Instant time,
    List<Long> orderIds
) {
}
