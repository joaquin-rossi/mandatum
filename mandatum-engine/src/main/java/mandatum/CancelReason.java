package mandatum;

public enum CancelReason {
    REQUESTED,
    // A newer order of the same participant would have traded with it
    SELF_TRADE
}
