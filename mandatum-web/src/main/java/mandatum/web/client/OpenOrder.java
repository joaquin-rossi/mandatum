package mandatum.web.client;

public record OpenOrder(String symbol, long orderId, String side, long price, long remaining) {}
