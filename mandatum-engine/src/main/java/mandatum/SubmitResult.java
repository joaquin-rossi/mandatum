package mandatum;

import java.util.List;

// rejection: null when the order was accepted
// filled: how much of it traded when it entered
// selfTrades: the participant's older orders that were canceled because this one would have traded with them
public record SubmitResult(
    long orderId,
    RejectReason rejection,
    long filled,
    List<Long> selfTrades
) {
}
