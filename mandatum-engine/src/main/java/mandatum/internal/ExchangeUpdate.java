package mandatum.internal;

sealed interface ExchangeUpdate {
    record SymbolCreated(String symbol, int decimals) implements ExchangeUpdate {}

    record DecimalsChanged(String symbol, int decimals) implements ExchangeUpdate {}

    record Connected(String participant) implements ExchangeUpdate {}

    record Disconnected(String participant) implements ExchangeUpdate {}
}
