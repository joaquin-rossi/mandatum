package mandatum;

public sealed interface ExchangeEvent {
    public record SymbolCreated(
        String symbol,
        int decimals,
        Currency currency,
        boolean paused
    ) implements ExchangeEvent {
    }

    public record DecimalsChanged(
        String symbol,
        int decimals
    ) implements ExchangeEvent {
    }

    public record CurrencyChanged(
        String symbol,
        Currency currency
    ) implements ExchangeEvent {
    }

    public record PausedChanged(
        String symbol,
        boolean paused
    ) implements ExchangeEvent {
    }
}
