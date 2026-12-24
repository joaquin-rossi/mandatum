package mandatum.web.client;

import java.time.Instant;

import mandatum.web.view.Format;

// price: null for any; expiresAt: null for never; trigger: null to enter right away
public record NewOrder(String symbol, String side, long qty, Long price, boolean canTake, boolean canMake, long minFill, Instant expiresAt, Trigger trigger) {
    // The price of the trade it waits for: at above or higher, or at below or lower. The other is null
    public record Trigger(Long above, Long below) {
        public boolean firesAt(long last) {
            return above != null ? last >= above : last <= below;
        }

        public String describe(int decimals) {
            return above != null ? Format.price(above, decimals) + " or higher" : Format.price(below, decimals) + " or lower";
        }
    }

    public boolean accepts(long other) {
        return price == null || (side.equals("BUY") ? other <= price : other >= price);
    }
}
