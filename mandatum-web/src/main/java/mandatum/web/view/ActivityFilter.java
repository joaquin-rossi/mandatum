package mandatum.web.view;

import java.util.Arrays;
import java.util.List;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// Which events of the activity are shown. types: empty for all of them
@Getter
@RequiredArgsConstructor
public enum ActivityFilter {
    ALL("", "All events", List.of()),
    TRADES("trades", "Trades", List.of("Filled")),
    SUBMITTED("submitted", "Submitted", List.of("Submitted")),
    CANCELED("canceled", "Canceled", List.of("Canceled")),
    REJECTED("rejected", "Rejected", List.of("Rejected", "CancelRejected", "ReduceRejected", "ReplaceRejected"));

    private final String param;
    private final String label;
    private final List<String> types;

    public static ActivityFilter of(String param) {
        return Arrays.stream(values()).filter(f -> f.param.equals(param)).findFirst().orElse(ALL);
    }
}
