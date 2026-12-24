package mandatum;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

public interface ExchangeHistory {
    // Empty when the order does not exist or belongs to another participant
    Optional<OrderDetails> order(String participant, long orderId);

    // Who sent it, also if it was rejected
    Optional<String> participant(long orderId);

    // The participant's open orders, oldest first
    List<TraderEvent.Open> openOrders(String participant);

    // In each symbol where it is not zero, by name
    List<Position> positions(String participant);

    // Those with open orders in the symbol or a position other than zero, by name
    List<SymbolParticipant> participants(String symbol);

    // With both participants
    Optional<TradeReport> trade(long tradeId);

    // Trades are public, but only the participant's own orders are included
    Optional<TradeDetails> trade(String participant, long tradeId);

    // Newest first
    List<TradeDetails> trades(String participant, String symbol, int limit);

    // The participant's, newest first
    List<OwnTrade> ownTrades(String participant, String symbol, Instant from, int limit);

    // Those of a day, in UTC, oldest first. Fails if it was deleted (HistoryGoneException)
    void ownTrades(String participant, LocalDate day, Consumer<OwnTrade> consumer);

    // One per interval with trades, oldest first, from the one that includes the given time. Whole
    // seconds; if they are not whole minutes too, it reads every trade since then.
    List<Candle> candles(String symbol, Duration interval, Instant from);

    // The participant's own events in every symbol, newest first
    default List<OrderDetails.Change> events(String participant, int limit) {
        return events(participant, Long.MAX_VALUE, limit);
    }

    // Those with an id before the given one, to go on from the last of another call
    default List<OrderDetails.Change> events(String participant, long before, int limit) {
        return events(participant, EventFilter.ALL, before, limit);
    }

    List<OrderDetails.Change> events(String participant, EventFilter filter, long before, int limit);

    // Those with an id after the given one, oldest first. Fails if there is no such event (IllegalArgumentException),
    // or some could be missing because their day was deleted (HistoryGoneException).
    List<OrderDetails.Change> eventsAfter(String participant, long after, int limit);

    // Every trade of a day, in UTC, with both participants. Fails if it was deleted (HistoryGoneException)
    void trades(LocalDate day, Consumer<TradeReport> consumer);
}
