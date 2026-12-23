package mandatum;

public record PriceQty(
    long price,
    long qty
) {
    public PriceQty {
        if (price <= 0) throw new IllegalArgumentException("price must be > 0: " + price);
        if (qty <= 0) throw new IllegalArgumentException("qty must be > 0: " + qty);
    }
}
