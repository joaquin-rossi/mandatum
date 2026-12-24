package mandatum;

public sealed interface ExchangeEvent {
    // The first one of a subscription, and again when it changes. announcement: null if there is none
    public record ExchangeStatus(
        boolean paused,
        String announcement
    ) implements ExchangeEvent {
    }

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
