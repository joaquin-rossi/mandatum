package mandatum.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

// Where to look for something in the history, which has a file per day: what the first of each one is.
// Changed by the writer, and read by any thread.
class HistoryDays {
    static final String CREATE = """
        CREATE TABLE IF NOT EXISTS history_file (
            day TEXT PRIMARY KEY,
            first_seq INTEGER NOT NULL,
            first_order_id INTEGER,
            first_trade_id INTEGER
        ) WITHOUT ROWID""";

    // Null while it has none
    private record First(long seq, Long orderId, Long tradeId) {}

    private final TreeMap<LocalDate, First> days = new TreeMap<>();
    private final PreparedStatement save;
    private boolean changed;

    HistoryDays(Connection connection) throws SQLException {
        save = connection.prepareStatement("INSERT OR REPLACE INTO history_file VALUES (?, ?, ?, ?)");
        try (var statement = connection.createStatement(); var row = statement.executeQuery("SELECT * FROM history_file")) {
            while (row.next()) {
                days.put(LocalDate.parse(row.getString("day")), new First(row.getLong("first_seq"),
                    HistoryTables.nullable(row, "first_order_id"), HistoryTables.nullable(row, "first_trade_id")));
            }
        }
    }

    synchronized void add(LocalDate day, Recorded r) {
        var first = days.get(day);
        var updated = first == null ? new First(r.seq(), null, null) : first;
        switch (r.event()) {
            case BookEvent.Submitted e -> updated = new First(updated.seq, lowest(updated.orderId, e.orderId()), updated.tradeId);
            case BookEvent.Rejected e -> updated = new First(updated.seq, lowest(updated.orderId, e.orderId()), updated.tradeId);
            case BookEvent.Matched e -> updated = new First(updated.seq, updated.orderId, lowest(updated.tradeId, e.tradeId()));
            default -> {}
        }
        if (updated.equals(first)) return;
        days.put(day, updated);
        changed = true;
    }

    // Around midnight an order may be recorded after a later one
    private static Long lowest(Long first, long id) {
        return first == null ? id : Long.valueOf(Math.min(first, id));
    }

    // Its file was lost, so it starts again
    synchronized void remove(LocalDate day) {
        days.remove(day);
    }

    // In the transaction that records what the events lead to
    synchronized void save() throws SQLException {
        if (!changed) return;
        changed = false;
        // The others have not changed since they were the last
        for (var day : days.descendingMap().entrySet().stream().limit(2).toList()) {
            save.setString(1, day.getKey().toString());
            save.setLong(2, day.getValue().seq);
            save.setObject(3, day.getValue().orderId);
            save.setObject(4, day.getValue().tradeId);
            save.executeUpdate();
        }
    }

    synchronized Optional<LocalDate> last() {
        return days.isEmpty() ? Optional.empty() : Optional.of(days.lastKey());
    }

    // Those that may have it: the one where it should be, and the one before because of what is said above
    synchronized List<LocalDate> withOrder(long orderId) {
        return days.descendingMap().entrySet().stream()
            .filter(d -> d.getValue().orderId != null && d.getValue().orderId <= orderId)
            .limit(2).map(d -> d.getKey()).toList();
    }

    synchronized List<LocalDate> withTrade(long tradeId) {
        return days.descendingMap().entrySet().stream()
            .filter(d -> d.getValue().tradeId != null && d.getValue().tradeId <= tradeId)
            .limit(2).map(d -> d.getKey()).toList();
    }

    synchronized List<LocalDate> from(LocalDate day) {
        return List.copyOf(days.tailMap(day).keySet());
    }

    synchronized boolean contains(LocalDate day) {
        return days.containsKey(day);
    }

    // Those that may have events after that one: all but the ones that ended before the next started
    synchronized List<LocalDate> after(long seq) {
        return days.entrySet().stream()
            .filter(d -> {
                var next = days.higherEntry(d.getKey());
                return next == null || next.getValue().seq - 1 > seq;
            })
            .map(d -> d.getKey()).toList();
    }

    // Newest first
    synchronized List<LocalDate> before(long seq) {
        return days.descendingMap().entrySet().stream().filter(d -> d.getValue().seq < seq).map(d -> d.getKey()).toList();
    }
}
