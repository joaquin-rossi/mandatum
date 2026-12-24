package mandatum;

// What the prices of a symbol are in, e.g. USD and $. Only for those who show them
public record Currency(String code, String sign) {
    public static final Currency USD = new Currency("USD", "$");

    public Currency {
        if (code == null || !code.matches("[A-Z0-9]{1,10}")) throw new IllegalArgumentException("The currency must have a code of 1 to 10 capital letters or digits");
        if (sign == null || !sign.matches("[^\\s\\p{Cntrl}]{1,5}")) throw new IllegalArgumentException("The currency must have a sign of 1 to 5 characters");
    }
}
