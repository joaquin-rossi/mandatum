package mandatum;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OrderTest {
    @ParameterizedTest
    @CsvSource({"0, 1", "-1, 1", "1, 0", "1, -1"})
    void priceAndQtyMustBePositive(long price, long qty) {
        assertThrows(IllegalArgumentException.class, () -> new PriceQty(price, qty));
    }

    @Test
    void sideAndLimitAreRequired() {
        assertThrows(NullPointerException.class, () -> new Order(null, new PriceQty(1, 1)));
        assertThrows(NullPointerException.class, () -> new Order(Side.BUY, null));
    }

    @ParameterizedTest
    @CsvSource({
        // Neither takes nor makes
        "1, 100, false, false, 0,",
        // To stay on the book it needs a price
        "1, , true, true, 0,",
        "1, 0, true, false, 0,",
        "0, 100, true, true, 0,",
        "5, 100, true, true, 6,",
        "5, 100, true, true, -1,",
        // Nothing trades when it enters
        "5, 100, false, true, 1,",
        // Nothing stays to expire
        "5, 100, true, false, 0, 2030-01-01T00:00:00Z",
        "5, 100, true, true, 0, +100000-01-01T00:00:00Z",
    })
    void parametersThatMakeNoSense(long qty, Long price, boolean canTake, boolean canMake, long minFill, Instant expiresAt) {
        assertThrows(IllegalArgumentException.class, () -> new Order(Side.BUY, qty, price, canTake, canMake, minFill, expiresAt, null));
    }

    @Test
    void anOrderThatOnlyWaitsForItsTriggerCanExpire() {
        new Order(Side.SELL, 1, null, true, false, 0, Instant.parse("2030-01-01T00:00:00Z"), new Trigger(null, 90L));
    }

    @ParameterizedTest
    @CsvSource({",", "1, 1", "0,", ", -1"})
    void aTriggerHasOnePrice(Long above, Long below) {
        assertThrows(IllegalArgumentException.class, () -> new Trigger(above, below));
    }
}
