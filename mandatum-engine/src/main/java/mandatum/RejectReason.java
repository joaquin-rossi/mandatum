package mandatum;

public enum RejectReason {
    UNKNOWN_SYMBOL,
    SYMBOL_PAUSED,
    EXCHANGE_PAUSED,
    UNKNOWN_ORDER,
    INVALID_QTY,
    // Less than its minFill would have traded
    MIN_FILL,
    // It cannot take, and would have traded
    WOULD_TAKE,
    // It expired before it was sent
    EXPIRED
}
