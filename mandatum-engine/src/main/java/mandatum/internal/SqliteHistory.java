package mandatum.internal;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import mandatum.Candle;
import mandatum.ExchangeHistory;
import mandatum.OrderDetails;
import mandatum.Position;
import mandatum.TradeDetails;
import mandatum.TraderEvent;

import lombok.RequiredArgsConstructor;

// Looks everything up in the database each time, so it takes no memory. Every query uses an index.
@RequiredArgsConstructor
class SqliteHistory implements ExchangeHistory, AutoCloseable {
    private interface Reader<T> {
        T read(ResultSet rows) throws SQLException;
    }

    private static final String ORDER = """
        SELECT * FROM event
        WHERE (order_id = ? AND participant = ?) OR (book_order_id = ? AND book_participant = ?)
        ORDER BY id""";
    private static final String TRADE = "SELECT * FROM event WHERE trade_id = ?";
    private static final String TRADES = """
        SELECT * FROM event WHERE symbol = ? AND trade_id IS NOT NULL
        ORDER BY trade_id DESC LIMIT ?""";
    private static final String CANDLES = "SELECT * FROM candle WHERE symbol = ? AND minute >= ? ORDER BY minute";
    // Each side stops at the limit by itself, instead of sorting everything the participant ever did.
    // Rested has no trader event.
    private static final String EVENTS = """
        SELECT * FROM (SELECT * FROM event WHERE participant = ? AND id < ? AND type <> 'Rested' ORDER BY id DESC LIMIT ?)
        UNION
        SELECT * FROM (SELECT * FROM event WHERE book_participant = ? AND id < ? ORDER BY id DESC LIMIT ?)
        ORDER BY id DESC LIMIT ?""";

    // Used only here, by one thread at a time
    private final Connection connection;

    @Override
    public Optional<OrderDetails> order(String participant, long orderId) {
        return query(ORDER, rows -> {
            OrderHistory history = null;
            while (rows.next()) {
                long id = rows.getLong("id");
                var time = EventTable.time(rows);
                for (var event : traderEvents(rows, participant)) {
                    if (event.orderId() != orderId) continue;
                    if (history == null) history = OrderHistory.startedBy(participant, event).orElse(null);
                    if (history != null && history.includes(participant, event)) history.add(new OrderDetails.Change(id, time, event));
                }
            }
            return Optional.ofNullable(history).map(OrderHistory::details);
        }, orderId, participant, orderId, participant);
    }

    @Override
    public List<TraderEvent.Open> openOrders(String participant) {
        return query("SELECT * FROM open_order WHERE participant = ? ORDER BY order_id", rows -> {
            var open = new ArrayList<TraderEvent.Open>();
            while (rows.next()) {
                var o = StateTables.order(rows);
                open.add(new TraderEvent.Open(o.symbol(), o.orderId(), o.side(), o.order()));
            }
            return open;
        }, participant);
    }

    @Override
    public List<Position> positions(String participant) {
        return query("SELECT * FROM position WHERE participant = ? AND qty <> 0 ORDER BY symbol", PositionTable::read, participant);
    }

    @Override
    public Optional<TradeDetails> trade(String participant, long tradeId) {
        return query(TRADE, rows -> trades(rows, participant), tradeId).stream().findFirst();
    }

    @Override
    public List<TradeDetails> trades(String participant, String symbol, int limit) {
        return query(TRADES, rows -> trades(rows, participant), symbol, limit);
    }

    @Override
    public List<Candle> candles(String symbol, Duration interval, Instant from) {
        var start = Candles.start(from, interval);
        if (interval.toSeconds() % CandleTable.INTERVAL.toSeconds() != 0) return Candles.join(tradesSince(symbol, start), interval);
        return Candles.join(query(CANDLES, CandleTable::read, symbol, start.getEpochSecond() / CandleTable.INTERVAL.toSeconds()), interval);
    }

    // Each as a candle, oldest first. The rows are read one by one, so the older trades are not.
    private List<Candle> tradesSince(String symbol, Instant start) {
        return query(TRADES, rows -> {
            var trades = new ArrayList<Candle>();
            while (rows.next()) {
                var time = EventTable.time(rows);
                if (time.isBefore(start)) break;
                if (EventTable.read(rows) instanceof BookEvent.Matched m) trades.add(Candles.of(time, m));
            }
            return trades.reversed();
        }, symbol, -1);
    }

    @Override
    public List<OrderDetails.Change> events(String participant, long before, int limit) {
        return query(EVENTS, rows -> {
            var changes = new ArrayList<OrderDetails.Change>();
            while (rows.next()) {
                long id = rows.getLong("id");
                var time = EventTable.time(rows);
                for (var event : traderEvents(rows, participant).reversed()) {
                    if (changes.size() < limit) changes.add(new OrderDetails.Change(id, time, event));
                }
            }
            return changes;
        }, participant, before, limit, participant, before, limit, limit);
    }

    private static List<TradeDetails> trades(ResultSet rows, String participant) throws SQLException {
        var trades = new ArrayList<TradeDetails>();
        while (rows.next()) {
            if (EventTable.read(rows) instanceof BookEvent.Matched m) trades.add(m.details(EventTable.time(rows), participant));
        }
        return trades;
    }

    private static List<TraderEvent> traderEvents(ResultSet row, String participant) throws SQLException {
        var events = new ArrayList<TraderEvent>();
        TraderEventMapper.map(EventTable.read(row), (p, e) -> {
            if (p.equals(participant)) events.add(e);
        });
        return events;
    }

    private synchronized <T> T query(String sql, Reader<T> reader, Object... params) {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) statement.setObject(i + 1, params[i]);
            try (var rows = statement.executeQuery()) {
                return reader.read(rows);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read the history", e);
        }
    }

    @Override
    public synchronized void close() throws SQLException {
        connection.close();
    }
}
