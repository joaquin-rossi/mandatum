package mandatum;

public sealed interface ExchangeEvent {
    public record SymbolCreated(
        String symbol,
        int decimals
    ) implements ExchangeEvent {
    }

    public record DecimalsChanged(
        String symbol,
        int decimals
    ) implements ExchangeEvent {
    }
}
