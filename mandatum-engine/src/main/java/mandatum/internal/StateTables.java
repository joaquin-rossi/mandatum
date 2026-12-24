package mandatum.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import mandatum.CancelReason;
import mandatum.Currency;
import mandatum.Order;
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
            paused INTEGER NOT NULL DEFAULT 0,
            currency TEXT NOT NULL,
            currency_sign TEXT NOT NULL,
            last_price INTEGER
        )""",
        """
        CREATE TABLE IF NOT EXISTS exchange (
            paused INTEGER NOT NULL,
            announcement TEXT
        )""",
        "INSERT INTO exchange (paused) SELECT 0 WHERE NOT EXISTS (SELECT 1 FROM exchange)",
        // Those on the book, and those waiting for their trigger. position: when it got there, which gives its priority
        // among the orders at its price
        """
        CREATE TABLE IF NOT EXISTS open_order (
            position INTEGER PRIMARY KEY,
            order_id INTEGER NOT NULL UNIQUE,
            symbol TEXT NOT NULL,
            participant TEXT NOT NULL,
            side TEXT NOT NULL,
            price INTEGER,
            remaining INTEGER NOT NULL,
            can_take INTEGER NOT NULL,
            can_make INTEGER NOT NULL,
            min_fill INTEGER NOT NULL,
            expires_at INTEGER,
            trigger_above INTEGER,
            trigger_below INTEGER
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

    private final PreparedStatement updateExchange;
    private final PreparedStatement addSymbol;
    private final PreparedStatement updateDecimals;
    private final PreparedStatement updateCurrency;
    private final PreparedStatement updatePaused;
    private final PreparedStatement addOrder;
    private final PreparedStatement updateOrder;
    private final PreparedStatement removeOrder;
    private final PreparedStatement updateProgress;
    private final PreparedStatement findOrder;
    private final PreparedStatement updateLastPrice;
    private final Map<String, Long> newLastPrices = new HashMap<>();
    private long lastSeq;
    private long nextOrderId;
    private long nextTradeId;

    StateTables(Connection connection) throws SQLException {
        updateExchange = connection.prepareStatement("UPDATE exchange SET paused = ?, announcement = ?");
        addSymbol = connection.prepareStatement("INSERT INTO symbol (name, decimals, currency, currency_sign) VALUES (?, ?, ?, ?)");
        updateDecimals = connection.prepareStatement("UPDATE symbol SET decimals = ? WHERE name = ?");
        updateCurrency = connection.prepareStatement("UPDATE symbol SET currency = ?, currency_sign = ? WHERE name = ?");
        updatePaused = connection.prepareStatement("UPDATE symbol SET paused = ? WHERE name = ?");
        addOrder = connection.prepareStatement("INSERT INTO open_order (order_id, symbol, participant, side, price, remaining, can_take, can_make, min_fill, expires_at, trigger_above, trigger_below) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        updateOrder = connection.prepareStatement("UPDATE open_order SET remaining = ? WHERE order_id = ?");
        removeOrder = connection.prepareStatement("DELETE FROM open_order WHERE order_id = ?");
        findOrder = connection.prepareStatement("SELECT * FROM open_order WHERE order_id = ?");
        updateLastPrice = connection.prepareStatement("UPDATE symbol SET last_price = ? WHERE name = ?");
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
        switch (entry.update()) {
            case ExchangeUpdate.ExchangeStatus e -> {
                updateExchange.setBoolean(1, e.paused());
                updateExchange.setString(2, e.announcement());
                updateOne(updateExchange);
            }
            case ExchangeUpdate.SymbolCreated s -> {
                addSymbol.setString(1, s.symbol());
                addSymbol.setInt(2, s.decimals());
                addSymbol.setString(3, s.currency().code());
                addSymbol.setString(4, s.currency().sign());
                updateOne(addSymbol);
            }
            case ExchangeUpdate.DecimalsChanged s -> {
                updateDecimals.setInt(1, s.decimals());
                updateDecimals.setString(2, s.symbol());
                updateOne(updateDecimals);
            }
            case ExchangeUpdate.CurrencyChanged s -> {
                updateCurrency.setString(1, s.currency().code());
                updateCurrency.setString(2, s.currency().sign());
                updateCurrency.setString(3, s.symbol());
                updateOne(updateCurrency);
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
                newLastPrices.put(e.symbol(), e.fill().price());
                setRemaining(e.maker().orderId(), e.maker().remaining());
            }
            case BookEvent.Opened e -> {
                var o = e.order();
                addOrder.setLong(1, e.orderId());
                addOrder.setString(2, e.symbol());
                addOrder.setString(3, e.participant());
                addOrder.setString(4, o.side().name());
                addOrder.setObject(5, o.price());
                addOrder.setLong(6, o.qty());
                addOrder.setBoolean(7, o.canTake());
                addOrder.setBoolean(8, o.canMake());
                addOrder.setLong(9, o.minFill());
                addOrder.setObject(10, o.expiresAt() == null ? null : HistoryTables.micros(o.expiresAt()));
                addOrder.setObject(11, o.trigger() == null ? null : o.trigger().above());
                addOrder.setObject(12, o.trigger() == null ? null : o.trigger().below());
                updateOne(addOrder);
            }
            case BookEvent.Reduced e -> setRemaining(e.orderId(), e.remaining());
            // If it is still open, an Opened follows
            case BookEvent.Triggered e -> setRemaining(e.orderId(), 0);
            case BookEvent.Replaced e -> setRemaining(e.orderId(), 0);
            case BookEvent.Canceled e -> {
                if (wasOpen(e.reason())) setRemaining(e.orderId(), 0);
            }
            case BookEvent.CancelRejected e -> {}
            case BookEvent.ReduceRejected e -> {}
            case BookEvent.ReplaceRejected e -> {}
            case BookEvent.LevelChanged e -> {}
        }
    }

    // Otherwise it was entering
    private static boolean wasOpen(CancelReason reason) {
        return switch (reason) {
            case REQUESTED, BY_EXCHANGE, SELF_TRADE, EXPIRED -> true;
            case CANNOT_MAKE, MIN_FILL, WOULD_TAKE -> false;
        };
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
        for (var last : newLastPrices.entrySet()) {
            updateLastPrice.setLong(1, last.getValue());
            updateLastPrice.setString(2, last.getKey());
            updateOne(updateLastPrice);
        }
        newLastPrices.clear();
    }

    long lastSeq() {
        return lastSeq;
    }

    // Anything else means the tables do not match the books
    private static void updateOne(PreparedStatement statement) throws SQLException {
        int rows = statement.executeUpdate();
        if (rows != 1) throw new SQLException("Inconsistent state: " + rows + " rows changed instead of 1");
    }

    // As it is in the table, which has to have it
    BookEvent.Opened order(long orderId) throws SQLException {
        findOrder.setLong(1, orderId);
        try (var row = findOrder.executeQuery()) {
            if (!row.next()) throw new SQLException("Inconsistent state: order " + orderId + " is not open");
            return order(row);
        }
    }

    static BookEvent.Opened order(ResultSet row) throws SQLException {
        var expiresAt = HistoryTables.nullable(row, "expires_at");
        return new BookEvent.Opened(row.getString("symbol"), row.getString("participant"), row.getLong("order_id"),
            new Order(Side.valueOf(row.getString("side")), row.getLong("remaining"), HistoryTables.nullable(row, "price"),
                row.getBoolean("can_take"), row.getBoolean("can_make"), row.getLong("min_fill"),
                expiresAt == null ? null : HistoryTables.time(expiresAt),
                HistoryTables.trigger(HistoryTables.nullable(row, "trigger_above"), HistoryTables.nullable(row, "trigger_below"))));
    }

    Journal.State read(Connection connection) throws SQLException {
        ExchangeUpdate.ExchangeStatus exchange;
        var symbols = new ArrayList<ExchangeUpdate.SymbolCreated>();
        var lastPrices = new HashMap<String, Long>();
        var orders = new ArrayList<BookEvent.Opened>();
        try (var statement = connection.createStatement()) {
            try (var row = statement.executeQuery("SELECT * FROM exchange")) {
                exchange = new ExchangeUpdate.ExchangeStatus(row.getBoolean("paused"), row.getString("announcement"));
            }
            try (var row = statement.executeQuery("SELECT * FROM symbol ORDER BY position")) {
                while (row.next()) {
                    symbols.add(new ExchangeUpdate.SymbolCreated(row.getString("name"), row.getInt("decimals"),
                        new Currency(row.getString("currency"), row.getString("currency_sign")), row.getBoolean("paused")));
                    lastPrices.put(row.getString("name"), HistoryTables.nullable(row, "last_price"));
                }
            }
            try (var row = statement.executeQuery("SELECT * FROM open_order ORDER BY position")) {
                while (row.next()) orders.add(order(row));
            }
        }
        return new Journal.State(exchange, symbols, lastPrices, orders, nextOrderId, nextTradeId);
    }
}
