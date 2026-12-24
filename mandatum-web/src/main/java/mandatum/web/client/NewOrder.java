package mandatum.web.client;

import java.time.Instant;

// price: null for any; expiresAt: null for never
public record NewOrder(String symbol, String side, long qty, Long price, boolean canTake, boolean canMake, long minFill, Instant expiresAt) {
    public boolean accepts(long other) {
        return price == null || (side.equals("BUY") ? other <= price : other >= price);
    }
}
