package mandatum;

import java.util.List;

// rejection: null when the order was accepted
// selfTrades: the participant's older orders that were canceled because this one would have traded with them
public record SubmitResult(
    long orderId,
    RejectReason rejection,
    List<Long> selfTrades
) {
}
