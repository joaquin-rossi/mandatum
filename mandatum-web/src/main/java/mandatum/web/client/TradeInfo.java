package mandatum.web.client;

import java.time.Instant;
import java.util.List;

// orderIds: the user's own orders in the trade
public record TradeInfo(long tradeId, String symbol, Fill fill, String aggressorSide, Instant time, List<Long> orderIds) {
    public record Fill(long price, long qty) {}
}
