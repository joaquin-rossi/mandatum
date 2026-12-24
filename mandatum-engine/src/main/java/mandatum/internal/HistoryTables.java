package mandatum.internal;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import mandatum.CancelReason;
import mandatum.Order;
import mandatum.PriceQty;
import mandatum.RejectReason;
import mandatum.Side;
import mandatum.Trigger;

// What the file of a day has. Everything is added once and never changes.
final class HistoryTables {
    static final String REJECTED = "rejection IS NOT NULL";
    static final String CHANGE_REJECTED = "type IN ('CancelRejected', 'ReduceRejected', 'ReplaceRejected')";

    private static final String[] CREATE = {
        // The symbols and the participants, which the others have by id
        """
        CREATE TABLE IF NOT EXISTS name (
            id INTEGER PRIMARY KEY,
            name TEXT NOT NULL UNIQUE
        )""",
        // Each order as it was sent. The times are microseconds since 1970; rejection: null when it was accepted
        """
        CREATE TABLE IF NOT EXISTS "order" (
            order_id INTEGER PRIMARY KEY,
            seq INTEGER NOT NULL,
            time INTEGER NOT NULL,
            symbol INTEGER NOT NULL REFERENCES name,
            participant INTEGER NOT NULL REFERENCES name,
            side TEXT NOT NULL,
            qty INTEGER NOT NULL,
            price INTEGER,
            can_take INTEGER NOT NULL,
            can_make INTEGER NOT NULL,
            min_fill INTEGER NOT NULL,
            expires_at INTEGER,
            rejection TEXT,
            trigger_above INTEGER,
            trigger_below INTEGER
        )""",
        // remaining: what each order was left with
        """
        CREATE TABLE IF NOT EXISTS trade (
            trade_id INTEGER PRIMARY KEY,
            seq INTEGER NOT NULL,
            time INTEGER NOT NULL,
            symbol INTEGER NOT NULL REFERENCES name,
            price INTEGER NOT NULL,
            qty INTEGER NOT NULL,
            taker_side TEXT NOT NULL,
            taker INTEGER NOT NULL REFERENCES name,
            taker_order INTEGER NOT NULL,
            taker_remaining INTEGER NOT NULL,
            maker INTEGER NOT NULL REFERENCES name,
            maker_order INTEGER NOT NULL,
            maker_remaining INTEGER NOT NULL
        )""",
        // What else happened to an order, or was asked for and rejected. remaining and price: in the
        // rejected ones, what was asked for
        """
        CREATE TABLE IF NOT EXISTS order_change (
            seq INTEGER PRIMARY KEY,
            time INTEGER NOT NULL,
            type TEXT NOT NULL,
            symbol INTEGER NOT NULL REFERENCES name,
            participant INTEGER NOT NULL REFERENCES name,
            order_id INTEGER NOT NULL,
            remaining INTEGER,
            reason TEXT,
            price INTEGER
        )""",
        "CREATE INDEX IF NOT EXISTS order_participant ON \"order\" (participant, seq)",
        "CREATE INDEX IF NOT EXISTS trade_symbol ON trade (symbol, trade_id)",
        "CREATE INDEX IF NOT EXISTS trade_taker ON trade (taker, seq)",
        "CREATE INDEX IF NOT EXISTS trade_maker ON trade (maker, seq)",
        "CREATE INDEX IF NOT EXISTS trade_taker_order ON trade (taker_order)",
        "CREATE INDEX IF NOT EXISTS trade_maker_order ON trade (maker_order)",
        "CREATE INDEX IF NOT EXISTS order_change_participant ON order_change (participant, seq)",
        "CREATE INDEX IF NOT EXISTS order_change_order ON order_change (order_id)",
        // To find the few rejections of who has a lot of everything else. The queries need the same conditions
        "CREATE INDEX IF NOT EXISTS order_rejected ON \"order\" (participant, seq) WHERE " + REJECTED,
        "CREATE INDEX IF NOT EXISTS order_change_rejected ON order_change (participant, seq) WHERE " + CHANGE_REJECTED,
    };

    // To be followed by a condition
    static final String ORDERS = """
        SELECT *, (SELECT name FROM name WHERE id = symbol) AS symbol_name, (SELECT name FROM name WHERE id = participant) AS participant_name
        FROM "order"\s""";
    static final String TRADES = """
        SELECT *, (SELECT name FROM name WHERE id = symbol) AS symbol_name, (SELECT name FROM name WHERE id = taker) AS taker_name,
            (SELECT name FROM name WHERE id = maker) AS maker_name
        FROM trade\s""";
    static final String CHANGES = """
        SELECT *, (SELECT name FROM name WHERE id = symbol) AS symbol_name, (SELECT name FROM name WHERE id = participant) AS participant_name
        FROM order_change\s""";

    interface RowReader {
        BookEvent read(ResultSet row) throws SQLException;
    }

    private HistoryTables() {}

    static void create(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            for (var sql : CREATE) statement.execute(sql);
            // The day was started by a version that did not have them
            for (var column : List.of("trigger_above", "trigger_below")) addColumn(statement, "order", column);
            addColumn(statement, "order_change", "price");
        }
    }

    private static void addColumn(Statement statement, String table, String column) throws SQLException {
        try (var row = statement.executeQuery("SELECT 1 FROM pragma_table_info('" + table + "') WHERE name = '" + column + "'")) {
            if (row.next()) return;
        }
        statement.execute("ALTER TABLE \"" + table + "\" ADD COLUMN " + column + " INTEGER");
    }

    // The others are a consequence of these
    static boolean includes(BookEvent event) {
        return !(event instanceof BookEvent.Opened || event instanceof BookEvent.LevelChanged);
    }

    static long micros(Instant time) {
        return ChronoUnit.MICROS.between(Instant.EPOCH, time);
    }

    static Instant time(long micros) {
        return Instant.EPOCH.plus(micros, ChronoUnit.MICROS);
    }

    static Long nullable(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    // The files of older days do not have it
    private static Long added(ResultSet row, String column) throws SQLException {
        var columns = row.getMetaData();
        for (int i = 1; i <= columns.getColumnCount(); i++) {
            if (columns.getColumnName(i).equals(column)) return nullable(row, column);
        }
        return null;
    }

    static Trigger trigger(Long above, Long below) {
        return above == null && below == null ? null : new Trigger(above, below);
    }

    static Recorded recorded(ResultSet row, RowReader reader) throws SQLException {
        return new Recorded(row.getLong("seq"), time(row.getLong("time")), reader.read(row));
    }

    static BookEvent order(ResultSet row) throws SQLException {
        var price = nullable(row, "price");
        var expiresAt = nullable(row, "expires_at");
        var order = new Order(Side.valueOf(row.getString("side")), row.getLong("qty"), price,
            row.getBoolean("can_take"), row.getBoolean("can_make"), row.getLong("min_fill"),
            expiresAt == null ? null : time(expiresAt), trigger(added(row, "trigger_above"), added(row, "trigger_below")));
        var rejection = row.getString("rejection");
        var symbol = row.getString("symbol_name");
        var participant = row.getString("participant_name");
        long orderId = row.getLong("order_id");
        return rejection == null ? new BookEvent.Submitted(symbol, participant, orderId, order)
            : new BookEvent.Rejected(symbol, participant, orderId, order, RejectReason.valueOf(rejection));
    }

    static BookEvent.Matched trade(ResultSet row) throws SQLException {
        return new BookEvent.Matched(row.getString("symbol_name"), row.getLong("trade_id"), new PriceQty(row.getLong("price"), row.getLong("qty")),
            Side.valueOf(row.getString("taker_side")),
            new BookEvent.MatchedOrder(row.getString("maker_name"), row.getLong("maker_order"), row.getLong("maker_remaining")),
            new BookEvent.MatchedOrder(row.getString("taker_name"), row.getLong("taker_order"), row.getLong("taker_remaining")));
    }

    static BookEvent change(ResultSet row) throws SQLException {
        var symbol = row.getString("symbol_name");
        var participant = row.getString("participant_name");
        long orderId = row.getLong("order_id");
        long remaining = row.getLong("remaining");
        var reason = row.getString("reason");
        var type = row.getString("type");
        return switch (type) {
            case "Triggered" -> new BookEvent.Triggered(symbol, participant, orderId);
            case "Reduced" -> new BookEvent.Reduced(symbol, participant, orderId, remaining, true);
            case "Replaced" -> new BookEvent.Replaced(symbol, participant, orderId, remaining, nullable(row, "price"), true);
            case "Canceled" -> new BookEvent.Canceled(symbol, participant, orderId, remaining, CancelReason.valueOf(reason), true);
            case "CancelRejected" -> new BookEvent.CancelRejected(symbol, participant, orderId, RejectReason.valueOf(reason));
            case "ReduceRejected" -> new BookEvent.ReduceRejected(symbol, participant, orderId, remaining, RejectReason.valueOf(reason));
            case "ReplaceRejected" -> new BookEvent.ReplaceRejected(symbol, participant, orderId, nullable(row, "remaining"), nullable(row, "price"), RejectReason.valueOf(reason));
            default -> throw new SQLException("Unknown type of change: " + type);
        };
    }

    static List<Recorded> after(Connection connection, long seq) throws SQLException {
        var events = new ArrayList<Recorded>();
        // By participant to use the indexes, which start with it
        read(connection, ORDERS + "WHERE participant IN (SELECT id FROM name) AND seq > " + seq, HistoryTables::order, events);
        read(connection, TRADES + "WHERE taker IN (SELECT id FROM name) AND seq > " + seq, HistoryTables::trade, events);
        read(connection, CHANGES + "WHERE seq > " + seq, HistoryTables::change, events);
        events.sort(Comparator.comparingLong(Recorded::seq));
        return events;
    }

    private static void read(Connection connection, String sql, RowReader reader, List<Recorded> to) throws SQLException {
        try (var statement = connection.createStatement(); var row = statement.executeQuery(sql)) {
            while (row.next()) to.add(recorded(row, reader));
        }
    }
}
