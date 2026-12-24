package mandatum.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import mandatum.Candle;

// One candle per symbol and minute with trades, updated in the same transaction as the events: longer
// ones are made from them, instead of from every trade.
class CandleTable {
    static final Duration INTERVAL = Duration.ofMinutes(1);

    private static final String CREATE = """
        CREATE TABLE IF NOT EXISTS candle (
            symbol TEXT NOT NULL,
            minute INTEGER NOT NULL,
            open INTEGER NOT NULL,
            high INTEGER NOT NULL,
            low INTEGER NOT NULL,
            close INTEGER NOT NULL,
            qty INTEGER NOT NULL,
            turnover INTEGER NOT NULL,
            trades INTEGER NOT NULL,
            last_trade_id INTEGER NOT NULL,
            PRIMARY KEY (symbol, minute)
        ) WITHOUT ROWID""";
    private static final String ADD = """
        INSERT INTO candle VALUES (?1, ?2, ?3, ?3, ?3, ?3, ?4, ?5, 1, ?6)
        ON CONFLICT DO UPDATE SET high = max(high, excluded.high), low = min(low, excluded.low), close = excluded.close,
            qty = qty + excluded.qty, turnover = turnover + excluded.turnover, trades = trades + 1, last_trade_id = excluded.last_trade_id""";

    private final PreparedStatement add;

    CandleTable(Connection connection) throws SQLException {
        add = connection.prepareStatement(ADD);
    }

    static void create(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(CREATE);
        }
    }

    void apply(Journal.Entry entry) throws SQLException {
        for (var event : entry.events()) {
            if (!(event instanceof BookEvent.Matched m)) continue;
            add.setString(1, m.symbol());
            add.setLong(2, entry.time().getEpochSecond() / INTERVAL.toSeconds());
            add.setLong(3, m.fill().price());
            add.setLong(4, m.fill().qty());
            add.setLong(5, Candles.turnover(m.fill()));
            add.setLong(6, m.tradeId());
            add.executeUpdate();
        }
    }

    static List<Candle> read(ResultSet rows) throws SQLException {
        var candles = new ArrayList<Candle>();
        while (rows.next()) {
            candles.add(new Candle(Instant.ofEpochSecond(rows.getLong("minute") * INTERVAL.toSeconds()), rows.getLong("open"), rows.getLong("high"),
                rows.getLong("low"), rows.getLong("close"), rows.getLong("qty"), rows.getLong("turnover"), rows.getLong("trades"), rows.getLong("last_trade_id")));
        }
        return candles;
    }
}
