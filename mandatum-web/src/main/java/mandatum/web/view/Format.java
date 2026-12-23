package mandatum.web.view;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import org.springframework.stereotype.Component;

// How values are written on the pages; templates use it as @fmt
@Component("fmt")
public class Format {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US).withZone(ZoneId.systemDefault());

    public static Instant now() {
        return Instant.now();
    }

    // Today's without the date
    public static String when(Instant time) {
        return LocalDate.ofInstant(time, ZoneId.systemDefault()).equals(LocalDate.now()) ? TIME.format(time) : DATE_TIME.format(time);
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

    public static String decimal(BigDecimal value) {
        return new DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(Locale.US)).format(value);
    }

    public static String side(String side) {
        return side.equals("BUY") ? "Buy" : "Sell";
    }

    // UNKNOWN_ORDER -> unknown order
    public static String reason(String reason) {
        return reason.equals("INVALID_QTY") ? "invalid quantity" : reason.toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    // CancelRejected -> Cancel rejected
    public static String event(String type) {
        return type.charAt(0) + type.substring(1).replaceAll("([A-Z])", " $1").toLowerCase(Locale.ROOT);
    }
}
