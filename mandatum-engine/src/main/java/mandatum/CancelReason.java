package mandatum;

public enum CancelReason {
    REQUESTED,
    // Whoever manages the exchange did it
    BY_EXCHANGE,
    // A newer order of the same participant would have traded with it
    SELF_TRADE,
    // It could not stay on the book: what did not trade when it entered
    CANNOT_MAKE,
    EXPIRED,
    // When its trigger fired, less than its minFill would have traded
    MIN_FILL,
    // When its trigger fired, it could not take and would have traded
    WOULD_TAKE
}
