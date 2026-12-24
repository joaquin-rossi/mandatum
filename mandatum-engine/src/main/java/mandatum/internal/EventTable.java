package mandatum.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.List;

import mandatum.CancelReason;
import mandatum.Order;
import mandatum.PriceQty;
import mandatum.RejectReason;
import mandatum.Side;

final class EventTable {
    private static final String CREATE = """
        CREATE TABLE IF NOT EXISTS event (
            id INTEGER PRIMARY KEY,
            time TEXT NOT NULL,
            type TEXT NOT NULL,
            symbol TEXT NOT NULL,
            participant TEXT,
            order_id INTEGER,
            side TEXT,
            price INTEGER,
            qty INTEGER,
            remaining INTEGER,
            reason TEXT,
            -- Only in Matched, where the columns above are the incoming order's
            trade_id INTEGER,
            book_participant TEXT,
            book_order_id INTEGER,
            book_remaining INTEGER
        )""";
    private static final String[] INDEXES = {
        "CREATE INDEX IF NOT EXISTS event_order ON event (order_id)",
        "CREATE INDEX IF NOT EXISTS event_book_order ON event (book_order_id) WHERE book_order_id IS NOT NULL",
        "CREATE INDEX IF NOT EXISTS event_trade ON event (trade_id) WHERE trade_id IS NOT NULL",
        "CREATE INDEX IF NOT EXISTS event_symbol_trade ON event (symbol, trade_id) WHERE trade_id IS NOT NULL",
        "CREATE INDEX IF NOT EXISTS event_participant ON event (participant) WHERE type <> 'Rested'",
        "CREATE INDEX IF NOT EXISTS event_book_participant ON event (book_participant) WHERE book_participant IS NOT NULL",
    };
    private static final String INSERT = """
        INSERT INTO event (time, type, symbol, participant, order_id, side, price, qty, remaining, reason,
                           trade_id, book_participant, book_order_id, book_remaining)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""";
    private static final String SYMBOL_CREATED = "SymbolCreated";

    private EventTable() {}

    static void create(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(CREATE);
            for (var sql : INDEXES) statement.execute(sql);
        }
    }

    static PreparedStatement prepareInsert(Connection connection) throws SQLException {
        return connection.prepareStatement(INSERT);
    }

    static void insert(PreparedStatement insert, Journal.Entry entry) throws SQLException {
        var time = entry.time().toString();
        if (entry.symbol() instanceof ExchangeUpdate.SymbolCreated created) {
            add(insert, time, SYMBOL_CREATED, created.symbol(), null, null, null, null, null, null, null);
        }
        for (var event : entry.events()) add(insert, time, event);
    }

    private static void add(PreparedStatement insert, String time, BookEvent event) throws SQLException {
        var type = event.getClass().getSimpleName();
        switch (event) {
            case BookEvent.Submitted e ->
                add(insert, time, type, e.symbol(), e.participant(), e.orderId(), e.order().side(), e.order().limit(), null, null, null);
            case BookEvent.Matched e ->
                add(insert, time, type, e.symbol(), e.incomingOrder().participant(), e.incomingOrder().orderId(),
                    e.aggressorSide(), e.fill(), e.incomingOrder().remaining(), null, e);
            case BookEvent.Rested e ->
                add(insert, time, type, e.symbol(), e.participant(), e.orderId(), e.side(), e.order(), null, null, null);
            case BookEvent.Reduced e ->
                add(insert, time, type, e.symbol(), e.participant(), e.orderId(), null, null, e.remaining(), null, null);
            case BookEvent.Canceled e ->
                add(insert, time, type, e.symbol(), e.participant(), e.orderId(), null, null, e.remaining(), e.reason(), null);
            case BookEvent.Rejected e ->
                add(insert, time, type, e.symbol(), e.participant(), e.orderId(), e.order().side(), e.order().limit(), null, e.reason(), null);
            case BookEvent.CancelRejected e ->
                add(insert, time, type, e.symbol(), e.participant(), e.orderId(), null, null, null, e.reason(), null);
            // The rejected quantity, which may be invalid, goes in remaining: what the order would have been left with
            case BookEvent.ReduceRejected e ->
                add(insert, time, type, e.symbol(), e.participant(), e.orderId(), null, null, e.newQty(), e.reason(), null);
            // A consequence of the others
            case BookEvent.LevelChanged e -> {}
        }
    }

    private static void add(PreparedStatement insert, String time, String type, String symbol, String participant, Long orderId,
                            Side side, PriceQty limit, Long remaining, Enum<?> reason, BookEvent.Matched match) throws SQLException {
        insert.setString(1, time);
        insert.setString(2, type);
        insert.setString(3, symbol);
        insert.setString(4, participant);
        insert.setObject(5, orderId, Types.BIGINT);
        insert.setString(6, side == null ? null : side.name());
        insert.setObject(7, limit == null ? null : limit.price(), Types.BIGINT);
        insert.setObject(8, limit == null ? null : limit.qty(), Types.BIGINT);
        insert.setObject(9, remaining, Types.BIGINT);
        insert.setString(10, reason == null ? null : reason.name());
        insert.setObject(11, match == null ? null : match.tradeId(), Types.BIGINT);
        insert.setString(12, match == null ? null : match.bookOrder().participant());
        insert.setObject(13, match == null ? null : match.bookOrder().orderId(), Types.BIGINT);
        insert.setObject(14, match == null ? null : match.bookOrder().remaining(), Types.BIGINT);
        insert.executeUpdate();
    }

    interface EntryConsumer {
        void accept(Journal.Entry entry) throws SQLException;
    }

    static void readAll(Connection connection, EntryConsumer consumer) throws SQLException {
        read(connection, "SELECT * FROM event ORDER BY id", consumer);
    }

    static void readTrades(Connection connection, EntryConsumer consumer) throws SQLException {
        read(connection, "SELECT * FROM event WHERE trade_id IS NOT NULL ORDER BY id", consumer);
    }

    private static void read(Connection connection, String sql, EntryConsumer consumer) throws SQLException {
        try (var statement = connection.createStatement(); var row = statement.executeQuery(sql)) {
            while (row.next()) {
                var time = time(row);
                consumer.accept(row.getString("type").equals(SYMBOL_CREATED)
                    ? new Journal.Entry(time, new ExchangeUpdate.SymbolCreated(row.getString("symbol"), 0, false), List.of())
                    : new Journal.Entry(time, null, List.of(read(row))));
            }
        }
    }

    static Instant time(ResultSet row) throws SQLException {
        return Instant.parse(row.getString("time"));
    }

    static BookEvent read(ResultSet row) throws SQLException {
        var symbol = row.getString("symbol");
        var participant = row.getString("participant");
        long orderId = row.getLong("order_id");
        long remaining = row.getLong("remaining");
        var type = row.getString("type");
        return switch (type) {
            case "Submitted" -> new BookEvent.Submitted(symbol, participant, orderId, new Order(side(row), priceQty(row)));
            case "Matched" -> new BookEvent.Matched(symbol, row.getLong("trade_id"), priceQty(row), side(row),
                new BookEvent.MatchedOrder(row.getString("book_participant"), row.getLong("book_order_id"), row.getLong("book_remaining")),
                new BookEvent.MatchedOrder(participant, orderId, remaining));
            case "Rested" -> new BookEvent.Rested(symbol, participant, orderId, side(row), priceQty(row));
            case "Reduced" -> new BookEvent.Reduced(symbol, participant, orderId, remaining);
            case "Canceled" -> new BookEvent.Canceled(symbol, participant, orderId, remaining, cancelReason(row));
            case "Rejected" -> new BookEvent.Rejected(symbol, participant, orderId, new Order(side(row), priceQty(row)), reason(row));
            case "CancelRejected" -> new BookEvent.CancelRejected(symbol, participant, orderId, reason(row));
            case "ReduceRejected" -> new BookEvent.ReduceRejected(symbol, participant, orderId, remaining, reason(row));
            default -> throw new SQLException("Unknown event type: " + type);
        };
    }

    private static Side side(ResultSet row) throws SQLException {
        return Side.valueOf(row.getString("side"));
    }

    private static PriceQty priceQty(ResultSet row) throws SQLException {
        return new PriceQty(row.getLong("price"), row.getLong("qty"));
    }

    // The first version did not record it
    private static CancelReason cancelReason(ResultSet row) throws SQLException {
        var reason = row.getString("reason");
        return reason == null ? CancelReason.REQUESTED : CancelReason.valueOf(reason);
    }

    private static RejectReason reason(ResultSet row) throws SQLException {
        return RejectReason.valueOf(row.getString("reason"));
    }
}
