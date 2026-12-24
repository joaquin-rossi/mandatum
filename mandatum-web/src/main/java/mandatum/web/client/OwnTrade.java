package mandatum.web.client;

import java.time.Instant;

// A trade of the user. taker: whether it was their order that made it happen
public record OwnTrade(long tradeId, Instant time, String symbol, long orderId, String side, TradeInfo.Fill fill, boolean taker) {}
