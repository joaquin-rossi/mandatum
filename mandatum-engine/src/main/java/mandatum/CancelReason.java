package mandatum;

public enum CancelReason {
    REQUESTED,
    // A newer order of the same participant would have traded with it
    SELF_TRADE,
    // It could not stay on the book: what did not trade when it entered
    CANNOT_MAKE,
    EXPIRED
}
