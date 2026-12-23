package mandatum;

public sealed interface ExchangeEvent {
    public record SymbolCreated(
        String symbol
    ) implements ExchangeEvent {
    }
}
