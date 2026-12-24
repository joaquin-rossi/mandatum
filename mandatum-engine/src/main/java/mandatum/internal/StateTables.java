package mandatum.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;

import mandatum.CancelReason;
import mandatum.PriceQty;
import mandatum.Side;

// The state the events in the history lead to, so opening the exchange reads only what is open now, however
// many events there are.
class StateTables {
    private static final String[] CREATE = {
        """
        CREATE TABLE IF NOT EXISTS symbol (
            position INTEGER PRIMARY KEY,
            name TEXT NOT NULL UNIQUE,
            decimals INTEGER NOT NULL DEFAULT 0,
            paused INTEGER NOT NULL DEFAULT 0
        )""",
        // position: when it got on the book, which gives its priority among the orders at its price
        """
        CREATE TABLE IF NOT EXISTS open_order (
            position INTEGER PRIMARY KEY,
            order_id INTEGER NOT NULL UNIQUE,
            symbol TEXT NOT NULL,
            participant TEXT NOT NULL,
            side TEXT NOT NULL,
            price INTEGER NOT NULL,
            remaining INTEGER NOT NULL,
            expires_at INTEGER
        )""",
        "CREATE INDEX IF NOT EXISTS open_order_participant ON open_order (participant, order_id)",
        // last_seq: the last event of the history that is included here
        """
        CREATE TABLE IF NOT EXISTS progress (
            last_seq INTEGER NOT NULL,
            next_order_id INTEGER NOT NULL,
            next_trade_id INTEGER NOT NULL
        )""",
        "INSERT INTO progress SELECT -1, 0, 0 WHERE NOT EXISTS (SELECT 1 FROM progress)",
        HistoryDays.CREATE,
    };

    private final PreparedStatement addSymbol;
    private final PreparedStatement updateDecimals;
    private final PreparedStatement updatePaused;
    private final PreparedStatement addOrder;
    private final PreparedStatement updateOrder;
    private final PreparedStatement removeOrder;
    private final PreparedStatement updateProgress;
    private long lastSeq;
    private long nextOrderId;
    private long nextTradeId;

    StateTables(Connection connection) throws SQLException {
        addSymbol = connection.prepareStatement("INSERT INTO symbol (name, decimals) VALUES (?, ?)");
        updateDecimals = connection.prepareStatement("UPDATE symbol SET decimals = ? WHERE name = ?");
        updatePaused = connection.prepareStatement("UPDATE symbol SET paused = ? WHERE name = ?");
        addOrder = connection.prepareStatement("INSERT INTO open_order (order_id, symbol, participant, side, price, remaining, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?)");
        updateOrder = connection.prepareStatement("UPDATE open_order SET remaining = ? WHERE order_id = ?");
        removeOrder = connection.prepareStatement("DELETE FROM open_order WHERE order_id = ?");
        updateProgress = connection.prepareStatement("UPDATE progress SET last_seq = ?, next_order_id = ?, next_trade_id = ?");
        try (var statement = connection.createStatement(); var row = statement.executeQuery("SELECT * FROM progress")) {
            row.next();
            lastSeq = row.getLong("last_seq");
            nextOrderId = row.getLong("next_order_id");
            nextTradeId = row.getLong("next_trade_id");
        }
    }

    static void create(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            for (var sql : CREATE) statement.execute(sql);
        }
    }

    // After the last entry of the transaction, saveProgress() has to be called
    void apply(Journal.Entry entry) throws SQLException {
        switch (entry.symbol()) {
            case ExchangeUpdate.SymbolCreated s -> {
                addSymbol.setString(1, s.symbol());
                addSymbol.setInt(2, s.decimals());
                updateOne(addSymbol);
            }
            case ExchangeUpdate.DecimalsChanged s -> {
                updateDecimals.setInt(1, s.decimals());
                updateDecimals.setString(2, s.symbol());
                updateOne(updateDecimals);
            }
            case ExchangeUpdate.PausedChanged s -> {
                updatePaused.setBoolean(1, s.paused());
                updatePaused.setString(2, s.symbol());
                updateOne(updatePaused);
            }
            case null, default -> {}
        }
        for (var event : entry.events()) apply(event);
    }

    private void apply(BookEvent event) throws SQLException {
        switch (event) {
            case BookEvent.Submitted e -> nextOrderId = Math.max(nextOrderId, e.orderId() + 1);
            case BookEvent.Rejected e -> nextOrderId = Math.max(nextOrderId, e.orderId() + 1);
            case BookEvent.Matched e -> {
                nextTradeId = Math.max(nextTradeId, e.tradeId() + 1);
                setRemaining(e.maker().orderId(), e.maker().remaining());
            }
            case BookEvent.Rested e -> {
                addOrder.setLong(1, e.orderId());
                addOrder.setString(2, e.symbol());
                addOrder.setString(3, e.participant());
                addOrder.setString(4, e.side().name());
                addOrder.setLong(5, e.order().price());
                addOrder.setLong(6, e.order().qty());
                addOrder.setObject(7, e.expiresAt() == null ? null : HistoryTables.micros(e.expiresAt()));
                updateOne(addOrder);
            }
            case BookEvent.Reduced e -> setRemaining(e.orderId(), e.remaining());
            // It was not on the book
            case BookEvent.Canceled e when e.reason() == CancelReason.CANNOT_MAKE -> {}
            case BookEvent.Canceled e -> setRemaining(e.orderId(), 0);
            case BookEvent.CancelRejected e -> {}
            case BookEvent.ReduceRejected e -> {}
            case BookEvent.LevelChanged e -> {}
        }
    }

    private void setRemaining(long orderId, long remaining) throws SQLException {
        if (remaining == 0) {
            removeOrder.setLong(1, orderId);
            updateOne(removeOrder);
        } else {
            updateOrder.setLong(1, remaining);
            updateOrder.setLong(2, orderId);
            updateOne(updateOrder);
        }
    }

    void saveProgress(long lastSeq) throws SQLException {
        this.lastSeq = lastSeq;
        updateProgress.setLong(1, lastSeq);
        updateProgress.setLong(2, nextOrderId);
        updateProgress.setLong(3, nextTradeId);
        updateOne(updateProgress);
    }

    long lastSeq() {
        return lastSeq;
    }

    // Anything else means the tables do not match the books
    private static void updateOne(PreparedStatement statement) throws SQLException {
        int rows = statement.executeUpdate();
        if (rows != 1) throw new SQLException("Inconsistent state: " + rows + " rows changed instead of 1");
    }

    static BookEvent.Rested order(ResultSet row) throws SQLException {
        var expiresAt = HistoryTables.nullable(row, "expires_at");
        return new BookEvent.Rested(row.getString("symbol"), row.getString("participant"), row.getLong("order_id"),
            Side.valueOf(row.getString("side")), new PriceQty(row.getLong("price"), row.getLong("remaining")),
            expiresAt == null ? null : HistoryTables.time(expiresAt));
    }

    Journal.State read(Connection connection) throws SQLException {
        var symbols = new ArrayList<ExchangeUpdate.SymbolCreated>();
        var orders = new ArrayList<BookEvent.Rested>();
        try (var statement = connection.createStatement()) {
            try (var row = statement.executeQuery("SELECT * FROM symbol ORDER BY position")) {
                while (row.next()) symbols.add(new ExchangeUpdate.SymbolCreated(row.getString("name"), row.getInt("decimals"), row.getBoolean("paused")));
            }
            try (var row = statement.executeQuery("SELECT * FROM open_order ORDER BY position")) {
                while (row.next()) orders.add(order(row));
            }
        }
        return new Journal.State(symbols, orders, nextOrderId, nextTradeId);
    }
}
