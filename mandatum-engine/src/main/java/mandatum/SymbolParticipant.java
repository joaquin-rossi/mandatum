package mandatum;

// What a participant has in a symbol: their open orders, how much is left in them, and their position
public record SymbolParticipant(
    String participant,
    long orders,
    long openBuy,
    long openSell,
    long position
) {
}
