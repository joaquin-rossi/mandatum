package mandatum;

import java.time.LocalDate;

public class HistoryGoneException extends RuntimeException {
    public HistoryGoneException(LocalDate day) {
        super("The history of " + day + " is not available any more");
    }
}
