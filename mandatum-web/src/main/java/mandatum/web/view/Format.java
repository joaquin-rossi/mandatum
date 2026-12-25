package mandatum.web.view;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import mandatum.web.client.MarketData;

import lombok.RequiredArgsConstructor;

// How values are written on the pages; templates use it as @fmt. Prices are whole numbers everywhere else: here
// their last digits, as many as the decimals of the symbol, go after the point.
@Component("fmt")
@RequiredArgsConstructor
public class Format {
    private final MarketData market;

    private static final String BYTES = " kMGTP", THOUSANDS = " KMBT";
    private static final BigDecimal THOUSAND = BigDecimal.valueOf(1000);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US).withZone(ZoneId.systemDefault());

    public static Instant now() {
        return Instant.now();
    }

    // Today's without the date
    public static String when(Instant time) {
        return LocalDate.ofInstant(time, ZoneId.systemDefault()).equals(LocalDate.now(ZoneId.systemDefault())) ? TIME.format(time) : DATE_TIME.format(time);
    }

    // Shorter ones, for the charts; live.js writes them the same way
    public static String time(Instant time) {
        return TIME.format(time);
    }

    public static String minute(Instant time) {
        return MINUTE.format(time);
    }

    public static String day(Instant time) {
        return DAY.format(time);
    }

    public static String dateTime(Instant time) {
        return DATE_TIME.format(time);
    }

    public static String status(String status, long filled) {
        return switch (status) {
            case "OPEN" -> filled > 0 ? "Partially filled" : "Open";
            case "CANCELED" -> filled > 0 ? "Partially filled, canceled" : "Canceled";
            default -> status.charAt(0) + status.substring(1).toLowerCase(Locale.ROOT);
        };
    }

    public static String number(Long value) {
        return value == null ? "–" : String.format(Locale.US, "%,d", value);
    }

    public int decimals(String symbol) {
        return unit(symbol).decimals();
    }

    public Unit unit(String symbol) {
        return market.book(symbol).map(MarketData.SymbolBook::unit).orElse(Unit.NONE);
    }

    // With the currency. It is for a price on its own: in the book and the axes of the charts there are only numbers
    public String money(String symbol, Number price) {
        return money(unit(symbol), price);
    }

    public static String money(Unit unit, Number price) {
        if (price == null) return "–";
        return withSign(unit, average(price instanceof BigDecimal b ? b : BigDecimal.valueOf(price.longValue()), unit.decimals()));
    }

    // $1.13B. For the large amounts, which take any width
    public String shortMoney(String symbol, BigDecimal amount) {
        return shortMoney(unit(symbol), amount);
    }

    public static String shortMoney(Unit unit, BigDecimal amount) {
        if (amount == null) return "–";
        var value = amount.movePointLeft(unit.decimals());
        int power = 0;
        // As it is rounded, so 999,999 is 1.00M and not 1,000.00K
        while (value.setScale(2, RoundingMode.HALF_UP).compareTo(THOUSAND) >= 0 && power < THOUSANDS.length() - 1) {
            value = value.movePointLeft(3);
            power++;
        }
        return power == 0 ? money(unit, amount) : withSign(unit, String.format(Locale.US, "%,.2f%s", value, THOUSANDS.charAt(power)));
    }

    private static String withSign(Unit unit, String number) {
        // $5, but kr 5
        boolean word = !unit.sign().isEmpty() && Character.isLetter(unit.sign().codePointBefore(unit.sign().length()));
        return unit.sign() + (word ? "\u00a0" : "") + number;
    }

    // 1.5 MB
    public static String bytes(long bytes) {
        int unit = 0;
        double value = bytes;
        while (value >= 1000 && unit < BYTES.length() - 1) {
            value /= 1000;
            unit++;
        }
        return unit == 0 ? bytes + " B" : String.format(Locale.US, value < 10 ? "%.1f %sB" : "%.0f %sB", value, BYTES.charAt(unit));
    }

    public static String rate(double perSecond) {
        return String.format(Locale.US, "%,.1f", perSecond);
    }

    public static String roles(List<String> roles) {
        return roles.stream().map(Format::action).collect(Collectors.joining(", "));
    }

    // See MarketSort
    public static String sort(String param) {
        return switch (param) {
            case "-change" -> "Highest change";
            case "change" -> "Lowest change";
            case "-volume" -> "Highest volume";
            case "-turnover" -> "Highest turnover";
            default -> "Symbol";
        };
    }

    // SYMBOL_PAUSED -> Symbol paused
    public static String action(String type) {
        return type.charAt(0) + type.substring(1).toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    // Always with all the decimals, so they line up
    public static String price(Long price, int decimals) {
        return price == null ? "–" : average(BigDecimal.valueOf(price), decimals);
    }

    // An average, which may be between two prices, or a sum of prices by quantities
    public static String average(BigDecimal price, int decimals) {
        return price == null ? "–" : String.format(Locale.US, "%,." + decimals + "f", price.movePointLeft(decimals));
    }

    // For the inputs, which take no thousands separators
    public static String input(Long price, int decimals) {
        return price == null ? null : BigDecimal.valueOf(price, decimals).toPlainString();
    }

    public static String side(String side) {
        return side.equals("BUY") ? "Buy" : "Sell";
    }

    // UNKNOWN_ORDER -> unknown order
    public static String reason(String reason) {
        return switch (reason) {
            case "INVALID_QTY" -> "invalid quantity";
            case "MIN_FILL" -> "less than its minimum could trade";
            case "WOULD_TAKE" -> "it would have traded on entry";
            case "EXPIRED" -> "it had already expired";
            default -> reason.toLowerCase(Locale.ROOT).replace('_', ' ');
        };
    }

    // CancelRejected -> Cancel rejected
    public static String event(String type) {
        type = type.replace("Replaced", "Changed").replace("Replace", "Change");
        return type.charAt(0) + type.substring(1).replaceAll("([A-Z])", " $1").toLowerCase(Locale.ROOT);
    }
}
