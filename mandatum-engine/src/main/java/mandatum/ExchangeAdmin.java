package mandatum;

// decimals: how many of the last digits of a symbol's prices are written after the point, from 0 to 8. Only for
// those who show prices: here they are always whole numbers.
public interface ExchangeAdmin {
    default void createSymbol(String symbol) {
        createSymbol(symbol, 0);
    }

    void createSymbol(String symbol, int decimals);

    void setDecimals(String symbol, int decimals);

    // A paused symbol rejects new orders. Those on its book stay, and can be reduced and canceled.
    void setPaused(String symbol, boolean paused);
}
