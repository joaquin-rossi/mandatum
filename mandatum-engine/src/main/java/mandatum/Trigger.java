package mandatum;

// A price at which the symbol has to trade: that one or higher, with above, or that one or lower, with below
public record Trigger(Long above, Long below) {
    public Trigger {
        if ((above == null) == (below == null)) throw new IllegalArgumentException("trigger requires above or below, and not both");
        if (above != null && above <= 0) throw new IllegalArgumentException("above must be > 0: " + above);
        if (below != null && below <= 0) throw new IllegalArgumentException("below must be > 0: " + below);
    }

    public boolean firedBy(long tradePrice) {
        return above != null ? tradePrice >= above : tradePrice <= below;
    }
}
