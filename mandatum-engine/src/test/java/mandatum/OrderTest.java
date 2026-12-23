package mandatum;

import static org.junit.jupiter.api.Assertions.assertThrows;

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
}
