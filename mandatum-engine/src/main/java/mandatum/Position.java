package mandatum;

// What a participant bought minus what they sold: negative when they sold more
public record Position(String symbol, long qty) {
}
