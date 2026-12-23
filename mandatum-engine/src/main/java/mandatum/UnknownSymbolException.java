package mandatum;

public class UnknownSymbolException extends IllegalArgumentException {
    public UnknownSymbolException(String symbol) {
        super("Symbol does not exist: " + symbol);
    }
}
