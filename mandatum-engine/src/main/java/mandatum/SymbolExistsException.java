package mandatum;

public class SymbolExistsException extends IllegalArgumentException {
    public SymbolExistsException(String symbol) {
        super("Symbol already exists: " + symbol);
    }
}
