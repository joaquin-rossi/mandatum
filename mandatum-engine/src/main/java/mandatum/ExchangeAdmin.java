package mandatum;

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
}
