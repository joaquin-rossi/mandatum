package mandatum.internal;

import java.time.Instant;

import mandatum.Side;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@AllArgsConstructor
class BookOrder {
    private final String owner;
    private final long orderId;
    private final Side side;
    private final long price;
    private long remaining;
    // Null if it never does
    private final Instant expiresAt;
}
