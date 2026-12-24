package mandatum.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import mandatum.Order;
import mandatum.RejectReason;

// Records the events in the file of their day, in UTC. A file of a past day is not touched again: it can be moved or deleted.
class HistoryWriter implements AutoCloseable {
    private final Path dir;
    private final HistoryDays days;
    private LocalDate day;
    private Connection connection;
    private PreparedStatement addName, addOrder, addTrade, addChange;
    private final Map<String, Long> names = new HashMap<>();

    HistoryWriter(Path dir, HistoryDays days) {
        this.dir = dir;
        this.days = days;
    }

    static Path file(Path dir, LocalDate day) {
        return dir.resolve(day + ".db");
    }

    static LocalDate day(Instant time) {
        return LocalDate.ofInstant(time, ZoneOffset.UTC);
    }

    // They are on disk when it returns
    void write(List<Recorded> events) throws SQLException {
        int from = 0;
        while (from < events.size()) {
            var day = day(events.get(from).time());
            // The clock may go back, but not the files
            var last = days.last().orElse(day);
            if (last.isAfter(day)) day = last;
            int to = from + 1;
            while (to < events.size() && !day(events.get(to).time()).isAfter(day)) to++;
            write(day, events.subList(from, to));
            from = to;
        }
    }

    // All of them or none
    private void write(LocalDate day, List<Recorded> events) throws SQLException {
        if (!day.equals(this.day)) open(day);
        try (var statement = connection.createStatement()) {
            statement.execute("BEGIN");
            for (var r : events) write(r);
            statement.execute("COMMIT");
        }
        for (var r : events) days.add(day, r);
    }

    private void open(LocalDate day) throws SQLException {
        close();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new SQLException("Cannot create " + dir, e);
        }
        if (Files.notExists(file(dir, day))) days.remove(day);
        connection = SqliteJournal.connect(file(dir, day));
        HistoryTables.create(connection);
        names.clear();
        try (var statement = connection.createStatement(); var row = statement.executeQuery("SELECT * FROM name")) {
            while (row.next()) names.put(row.getString("name"), row.getLong("id"));
        }
        addName = connection.prepareStatement("INSERT INTO name VALUES (?, ?)");
        addOrder = connection.prepareStatement("INSERT INTO \"order\" VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        addTrade = connection.prepareStatement("INSERT INTO trade VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        addChange = connection.prepareStatement("INSERT INTO order_change VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)");
        this.day = day;
    }

    private void write(Recorded r) throws SQLException {
        switch (r.event()) {
            case BookEvent.Submitted e -> order(r.seq(), r.time(), e.symbol(), e.participant(), e.orderId(), e.order(), null);
            case BookEvent.Rejected e -> order(r.seq(), r.time(), e.symbol(), e.participant(), e.orderId(), e.order(), e.reason());
            case BookEvent.Matched e -> insert(addTrade, e.tradeId(), r.seq(), HistoryTables.micros(r.time()), id(e.symbol()), e.fill().price(), e.fill().qty(),
                e.takerSide().name(), id(e.taker().participant()), e.taker().orderId(), e.taker().remaining(),
                id(e.maker().participant()), e.maker().orderId(), e.maker().remaining());
            case BookEvent.Triggered e -> change(r, e.symbol(), e.participant(), e.orderId(), null, null, null);
            case BookEvent.Reduced e -> change(r, e.symbol(), e.participant(), e.orderId(), e.remaining(), null, null);
            case BookEvent.Replaced e -> change(r, e.symbol(), e.participant(), e.orderId(), e.remaining(), e.price(), null);
            case BookEvent.Canceled e -> change(r, e.symbol(), e.participant(), e.orderId(), e.remaining(), null, e.reason());
            case BookEvent.CancelRejected e -> change(r, e.symbol(), e.participant(), e.orderId(), null, null, e.reason());
            case BookEvent.ReduceRejected e -> change(r, e.symbol(), e.participant(), e.orderId(), e.newQty(), null, e.reason());
            case BookEvent.ReplaceRejected e -> change(r, e.symbol(), e.participant(), e.orderId(), e.newQty(), e.newPrice(), e.reason());
            case BookEvent.Opened e -> {}
            case BookEvent.LevelChanged e -> {}
        }
    }

    private void order(long seq, Instant time, String symbol, String participant, long orderId, Order o, RejectReason rejection) throws SQLException {
        insert(addOrder, orderId, seq, HistoryTables.micros(time), id(symbol), id(participant), o.side().name(), o.qty(), o.price(),
            o.canTake(), o.canMake(), o.minFill(),
            o.expiresAt() == null ? null : HistoryTables.micros(o.expiresAt()), rejection == null ? null : rejection.name(),
            o.trigger() == null ? null : o.trigger().above(), o.trigger() == null ? null : o.trigger().below());
    }

    private void change(Recorded r, String symbol, String participant, long orderId, Long remaining, Long price, Enum<?> reason) throws SQLException {
        insert(addChange, r.seq(), HistoryTables.micros(r.time()), r.event().getClass().getSimpleName(), id(symbol), id(participant), orderId, remaining,
            reason == null ? null : reason.name(), price);
    }

    private long id(String name) throws SQLException {
        var id = names.get(name);
        if (id == null) {
            id = names.size() + 1L;
            insert(addName, id, name);
            names.put(name, id);
        }
        return id;
    }

    private static void insert(PreparedStatement statement, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
        statement.executeUpdate();
    }

    @Override
    public void close() throws SQLException {
        day = null;
        if (connection == null) return;
        // Everything in the file itself, even if somebody is still reading it
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        } finally {
            connection.close();
            connection = null;
        }
    }
}
