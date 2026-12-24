package mandatum.internal;

import mandatum.Currency;

sealed interface ExchangeUpdate {
    record ExchangeStatus(boolean paused, String announcement) implements ExchangeUpdate {}

    record SymbolCreated(String symbol, int decimals, Currency currency, boolean paused) implements ExchangeUpdate {}

    record DecimalsChanged(String symbol, int decimals) implements ExchangeUpdate {}

    record CurrencyChanged(String symbol, Currency currency) implements ExchangeUpdate {}

    record PausedChanged(String symbol, boolean paused) implements ExchangeUpdate {}

    record Connected(String participant) implements ExchangeUpdate {}

    record Disconnected(String participant) implements ExchangeUpdate {}
}
