package mandatum;

import java.util.List;
import java.util.Optional;

// What happened to past and current orders and trades
public interface ExchangeHistory {
    // Empty when the order does not exist or belongs to another participant
    Optional<OrderDetails> order(String participant, long orderId);

    // Trades are public, but only the participant's own orders are included
    Optional<TradeDetails> trade(String participant, long tradeId);

    // Newest first
    List<TradeDetails> trades(String participant, String symbol, int limit);

    // The participant's own events in every symbol, newest first
    List<OrderDetails.Change> events(String participant, int limit);
}
