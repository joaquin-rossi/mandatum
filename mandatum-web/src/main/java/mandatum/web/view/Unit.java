package mandatum.web.view;

// What the prices of a symbol are in: how many of their last digits go after the point, and the currency
public record Unit(int decimals, String currency, String sign) {
    static final Unit NONE = new Unit(0, "", "");

    // USD ($)
    public String describe() {
        return currency.equals(sign) ? currency : currency + " (" + sign + ")";
    }
}
