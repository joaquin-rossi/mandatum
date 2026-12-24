package mandatum.web.client;

// price: null for any; waiting: for the trade that triggers it, so not on the book
public record OpenOrder(String symbol, long orderId, String side, Long price, long remaining, boolean waiting) {}
