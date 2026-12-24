package mandatum;

import java.util.List;

// decimals: how many of the last digits of a symbol's prices are written after the point, from 0 to 8. Only for
// those who show prices: here they are always whole numbers.
public interface ExchangeAdmin {
    default void createSymbol(String symbol) {
        createSymbol(symbol, 0);
    }

    default void createSymbol(String symbol, int decimals) {
        createSymbol(symbol, decimals, Currency.USD);
    }

    void createSymbol(String symbol, int decimals, Currency currency);

    void setDecimals(String symbol, int decimals);

    void setCurrency(String symbol, Currency currency);

    // A paused symbol rejects new orders. Those on its book stay, and can be reduced and canceled.
    void setPaused(String symbol, boolean paused);

    // While the exchange is paused every symbol rejects new orders. Each one keeps its own pause for when it is resumed.
    void setPaused(boolean paused);

    // What everybody has to know, as text; null to remove it
    void setAnnouncement(String announcement);

    // The orders of a participant, who is told that the exchange canceled them. False if it is not open
    boolean cancel(String participant, String symbol, long orderId);

    List<Long> cancelAll(String participant);

    List<Long> cancelAll(String participant, String symbol);

    // The orders of every participant in a symbol, as one operation
    List<Long> clear(String symbol);
}
