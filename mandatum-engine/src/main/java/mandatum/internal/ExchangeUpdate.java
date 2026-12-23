package mandatum.internal;

sealed interface ExchangeUpdate {
    record SymbolCreated(String symbol) implements ExchangeUpdate {}

    record Connected(String participant) implements ExchangeUpdate {}

    record Disconnected(String participant) implements ExchangeUpdate {}
}
