package mandatum.internal;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import mandatum.Candle;
import mandatum.EventFilter;
import mandatum.ExchangeHistory;
import mandatum.HistoryGoneException;
import mandatum.OrderDetails;
import mandatum.OwnTrade;
import mandatum.Position;
import mandatum.SymbolParticipant;
import mandatum.TradeDetails;
import mandatum.TradeReport;
import mandatum.TraderEvent;

import lombok.RequiredArgsConstructor;

// Looks everything up in the databases each time, so it takes no memory. Every query uses an index.
// The days whose file is not there any more are left out.
// What takes several queries only sees up to the last event there was before the first one, for it not to have an event
// without one that was before it.
@RequiredArgsConstructor
class SqliteHistory implements ExchangeHistory, AutoCloseable {
    private static final int MAX_OPEN_DAYS = 8;

    private interface Reader<T> {
        T read(ResultSet rows) throws SQLException;
    }

    private static final String SYMBOL_TRADES = HistoryTables.TRADES + "WHERE symbol = (SELECT id FROM name WHERE name = ?) ORDER BY trade_id DESC LIMIT ?";
    private static final String CANDLES = "SELECT * FROM candle WHERE symbol = ? AND minute >= ? ORDER BY minute";
    // With the column that has the participant
    private static final String EVENTS = "WHERE %s = (SELECT id FROM name WHERE name = ?) AND seq < ? ORDER BY seq DESC LIMIT ?";
    private static final String IN_SYMBOL = "AND symbol = (SELECT id FROM name WHERE name = ?) ";
    private static final String OWN_TRADES = "WHERE %s = (SELECT id FROM name WHERE name = ?) " + IN_SYMBOL + "AND time >= ? ORDER BY seq DESC LIMIT ?";
    private static final String DAY_TRADES = "WHERE taker = (SELECT id FROM name WHERE name = ?) OR maker = (SELECT id FROM name WHERE name = ?) ORDER BY trade_id";
    private static final String PARTICIPANTS = """
        SELECT participant, sum(orders) AS orders, sum(buy) AS buy, sum(sell) AS sell, sum(position) AS position FROM (
            SELECT participant, 1 AS orders, iif(side = 'BUY', remaining, 0) AS buy, iif(side = 'SELL', remaining, 0) AS sell, 0 AS position
            FROM open_order WHERE symbol = ?
            UNION ALL
            SELECT participant, 0, 0, 0, qty FROM position WHERE symbol = ? AND qty <> 0
        ) GROUP BY participant ORDER BY participant""";
    private static final String EVENTS_AFTER = "WHERE %s = (SELECT id FROM name WHERE name = ?) AND seq > ? AND seq <= ? ORDER BY seq LIMIT ?";

    private static final Set<Class<? extends TraderEvent>> REJECTIONS = Set.of(TraderEvent.CancelRejected.class, TraderEvent.ReduceRejected.class, TraderEvent.ReplaceRejected.class);

    // types: those of the events it has
    private record Source(String select, String participant, HistoryTables.RowReader reader, Set<Class<? extends TraderEvent>> types) {
        // To be added to a query, to only get those types. Null if it has none of them
        String only(Set<Class<? extends TraderEvent>> wanted) {
            var own = wanted.isEmpty() ? types : types.stream().filter(wanted::contains).collect(Collectors.toSet());
            if (own.isEmpty()) return null;
            if (own.equals(types)) return "";
            if (own.equals(REJECTIONS)) return "AND " + HistoryTables.CHANGE_REJECTED + " ";
            if (select.equals(HistoryTables.ORDERS)) return own.contains(TraderEvent.Rejected.class) ? "AND " + HistoryTables.REJECTED + " " : "AND rejection IS NULL ";
            return own.stream().map(t -> "'" + t.getSimpleName() + "'").sorted().collect(Collectors.joining(", ", "AND type IN (", ") "));
        }
    }

    private static final List<Source> SOURCES = List.of(
        new Source(HistoryTables.ORDERS, "participant", HistoryTables::order, Set.of(TraderEvent.Submitted.class, TraderEvent.Rejected.class)),
        new Source(HistoryTables.TRADES, "taker", HistoryTables::trade, Set.of(TraderEvent.Filled.class)),
        new Source(HistoryTables.TRADES, "maker", HistoryTables::trade, Set.of(TraderEvent.Filled.class)),
        new Source(HistoryTables.CHANGES, "participant", HistoryTables::change, Set.of(TraderEvent.Triggered.class, TraderEvent.Reduced.class, TraderEvent.Replaced.class,
            TraderEvent.Canceled.class, TraderEvent.CancelRejected.class, TraderEvent.ReduceRejected.class, TraderEvent.ReplaceRejected.class)));

    private final Connection state;
    private final Path dir;
    private final HistoryDays days;
    // The last ones used. Each connection is used by one thread at a time
    private final LinkedHashMap<LocalDate, Connection> open = new LinkedHashMap<>(16, 0.75f, true);

    @Override
    public Optional<OrderDetails> order(String participant, long orderId) {
        long last = lastSeq();
        for (var day : days.withOrder(orderId)) {
            var submitted = events(day, HistoryTables.ORDERS + "WHERE order_id = ? AND seq <= ?", HistoryTables::order, orderId, last);
            if (submitted.isEmpty()) continue;
            var history = traderEvents(submitted.getFirst().event(), participant).stream()
                .flatMap(e -> OrderHistory.startedBy(participant, e).stream()).findFirst();
            history.ifPresent(h -> {
                add(h, participant, submitted);
                for (var later : days.from(day)) {
                    if (h.isOpen()) add(h, participant, orderEvents(later, orderId, last));
                }
            });
            return history.map(OrderHistory::details);
        }
        return Optional.empty();
    }

    private List<Recorded> orderEvents(LocalDate day, long orderId, long last) {
        var events = events(day, HistoryTables.TRADES + "WHERE (taker_order = ? OR maker_order = ?) AND seq <= ?", HistoryTables::trade, orderId, orderId, last);
        events.addAll(events(day, HistoryTables.CHANGES + "WHERE order_id = ? AND seq <= ?", HistoryTables::change, orderId, last));
        events.sort(Comparator.comparingLong(Recorded::seq));
        return events;
    }

    private static void add(OrderHistory history, String participant, List<Recorded> events) {
        for (var r : events) {
            for (var event : traderEvents(r.event(), participant)) {
                if (history.includes(participant, event)) history.add(new OrderDetails.Change(r.seq(), r.time(), event));
            }
        }
    }

    @Override
    public Optional<String> participant(long orderId) {
        return days.withOrder(orderId).stream()
            .flatMap(day -> events(day, HistoryTables.ORDERS + "WHERE order_id = ?", HistoryTables::order, orderId).stream())
            .map(r -> r.event() instanceof BookEvent.Submitted e ? e.participant() : ((BookEvent.Rejected) r.event()).participant())
            .findFirst();
    }

    @Override
    public List<TraderEvent.Open> openOrders(String participant) {
        return queryState("SELECT * FROM open_order WHERE participant = ? ORDER BY order_id", rows -> {
            var open = new ArrayList<TraderEvent.Open>();
            while (rows.next()) {
                var o = StateTables.order(rows);
                open.add(new TraderEvent.Open(o.symbol(), o.orderId(), o.order()));
            }
            return open;
        }, participant);
    }

    @Override
    public List<Position> positions(String participant) {
        return queryState("SELECT * FROM position WHERE participant = ? AND qty <> 0 ORDER BY symbol", PositionTable::read, participant);
    }

    @Override
    public List<SymbolParticipant> participants(String symbol) {
        return queryState(PARTICIPANTS, rows -> {
            var participants = new ArrayList<SymbolParticipant>();
            while (rows.next()) {
                participants.add(new SymbolParticipant(rows.getString("participant"), rows.getLong("orders"), rows.getLong("buy"), rows.getLong("sell"), rows.getLong("position")));
            }
            return participants;
        }, symbol, symbol);
    }

    @Override
    public Optional<TradeDetails> trade(String participant, long tradeId) {
        return recordedTrade(tradeId).map(r -> details(r, participant));
    }

    @Override
    public Optional<TradeReport> trade(long tradeId) {
        return recordedTrade(tradeId).map(r -> ((BookEvent.Matched) r.event()).report(r.time()));
    }

    private Optional<Recorded> recordedTrade(long tradeId) {
        return days.withTrade(tradeId).stream()
            .flatMap(day -> events(day, HistoryTables.TRADES + "WHERE trade_id = ?", HistoryTables::trade, tradeId).stream())
            .findFirst();
    }

    @Override
    public List<OwnTrade> ownTrades(String participant, String symbol, Instant from, int limit) {
        var trades = new ArrayList<OwnTrade>();
        for (var day : days.from(HistoryWriter.day(from)).reversed()) {
            int missing = limit - trades.size();
            if (missing == 0) break;
            Stream.of("taker", "maker")
                .flatMap(p -> events(day, HistoryTables.TRADES + OWN_TRADES.formatted(p), HistoryTables::trade, participant, symbol, HistoryTables.micros(from), missing).stream())
                .sorted(Comparator.comparingLong(Recorded::seq).reversed())
                .limit(missing)
                .forEach(r -> trades.add(((BookEvent.Matched) r.event()).own(r.time(), participant)));
        }
        return trades;
    }

    @Override
    public List<TradeDetails> trades(String participant, String symbol, int limit) {
        var trades = new ArrayList<TradeDetails>();
        for (var day : days.before(Long.MAX_VALUE)) {
            if (trades.size() == limit) break;
            events(day, SYMBOL_TRADES, HistoryTables::trade, symbol, limit - trades.size()).forEach(r -> trades.add(details(r, participant)));
        }
        return trades;
    }

    private static TradeDetails details(Recorded r, String participant) {
        return ((BookEvent.Matched) r.event()).details(r.time(), participant);
    }

    @Override
    public List<Candle> candles(String symbol, Duration interval, Instant from) {
        var start = Candles.start(from, interval);
        if (interval.toSeconds() % CandleTable.INTERVAL.toSeconds() != 0) return Candles.join(tradesSince(symbol, start), interval);
        return Candles.join(queryState(CANDLES, CandleTable::read, symbol, start.getEpochSecond() / CandleTable.INTERVAL.toSeconds()), interval);
    }

    // Each as a candle, oldest first. The rows are read one by one, so the older trades are not.
    private List<Candle> tradesSince(String symbol, Instant start) {
        var trades = new ArrayList<Candle>();
        for (var day : days.from(HistoryWriter.day(start)).reversed()) {
            query(day, SYMBOL_TRADES, rows -> {
                while (rows.next()) {
                    var time = HistoryTables.time(rows.getLong("time"));
                    if (time.isBefore(start)) break;
                    trades.add(Candles.of(time, HistoryTables.trade(rows)));
                }
                return null;
            }, symbol, -1);
        }
        return trades.reversed();
    }

    @Override
    public List<OrderDetails.Change> events(String participant, EventFilter filter, long before, int limit) {
        long end = Math.min(before, lastSeq() + 1);
        var changes = new ArrayList<OrderDetails.Change>();
        for (var day : days.before(end)) {
            int missing = limit - changes.size();
            if (missing == 0) break;
            var events = filter.symbol() == null ? merged(day, EVENTS, filter.types(), missing, participant, end)
                : merged(day, EVENTS.replace("ORDER BY", IN_SYMBOL + "ORDER BY"), filter.types(), missing, participant, end, filter.symbol());
            events.descendingMap().values().stream()
                .flatMap(r -> changes(r, participant).reversed().stream())
                .limit(missing)
                .forEach(changes::add);
        }
        return changes;
    }

    @Override
    public List<OrderDetails.Change> eventsAfter(String participant, long after, int limit) {
        long last = lastSeq();
        if (after > last) throw new IllegalArgumentException("There is no event " + after);
        var changes = new ArrayList<OrderDetails.Change>();
        for (var day : days.after(after)) {
            int missing = limit - changes.size();
            if (missing <= 0) break;
            checkExists(day);
            merged(day, EVENTS_AFTER, Set.of(), missing, participant, after, last).values().stream()
                .limit(missing)
                .flatMap(r -> changes(r, participant).stream())
                .forEach(changes::add);
        }
        return changes;
    }

    private long lastSeq() {
        return queryState("SELECT last_seq FROM progress", rows -> rows.getLong(1));
    }

    private void checkExists(LocalDate day) {
        if (Files.notExists(HistoryWriter.file(dir, day))) throw new HistoryGoneException(day);
    }

    // By seq. Each source stops at the limit by itself, instead of sorting everything the participant ever did
    private TreeMap<Long, Recorded> merged(LocalDate day, String condition, Set<Class<? extends TraderEvent>> types, int limit, Object... params) {
        var merged = new TreeMap<Long, Recorded>();
        var all = Arrays.copyOf(params, params.length + 1);
        all[params.length] = limit;
        for (var s : SOURCES) {
            var only = s.only(types);
            if (only != null) events(day, s.select() + condition.formatted(s.participant()).replace("ORDER BY", only + "ORDER BY"), s.reader(), all).forEach(r -> merged.put(r.seq(), r));
        }
        return merged;
    }

    private static List<OrderDetails.Change> changes(Recorded r, String participant) {
        return traderEvents(r.event(), participant).stream().map(e -> new OrderDetails.Change(r.seq(), r.time(), e)).toList();
    }

    @Override
    public void trades(LocalDate day, Consumer<TradeReport> consumer) {
        eachTrade(day, "ORDER BY trade_id", (time, trade) -> consumer.accept(trade.report(time)));
    }

    @Override
    public void ownTrades(String participant, LocalDate day, Consumer<OwnTrade> consumer) {
        eachTrade(day, DAY_TRADES, (time, trade) -> consumer.accept(trade.own(time, participant)), participant, participant);
    }

    // With its own connection, as it may take long
    private void eachTrade(LocalDate day, String condition, BiConsumer<Instant, BookEvent.Matched> consumer, Object... params) {
        if (!days.contains(day)) return;
        checkExists(day);
        try (var connection = SqliteJournal.connectReader(HistoryWriter.file(dir, day))) {
            query(connection, HistoryTables.TRADES + condition, rows -> {
                while (rows.next()) consumer.accept(HistoryTables.time(rows.getLong("time")), HistoryTables.trade(rows));
                return null;
            }, params);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read the history of " + day, e);
        }
    }

    private static List<TraderEvent> traderEvents(BookEvent event, String participant) {
        var events = new ArrayList<TraderEvent>();
        TraderEventMapper.map(event, (p, e) -> {
            if (p.equals(participant)) events.add(e);
        });
        return events;
    }

    private List<Recorded> events(LocalDate day, String sql, HistoryTables.RowReader reader, Object... params) {
        var events = new ArrayList<Recorded>();
        query(day, sql, rows -> {
            while (rows.next()) events.add(HistoryTables.recorded(rows, reader));
            return null;
        }, params);
        return events;
    }

    private synchronized <T> T queryState(String sql, Reader<T> reader, Object... params) {
        try {
            return query(state, sql, reader, params);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read the state", e);
        }
    }

    // The reader is not called if the day has no file
    private synchronized void query(LocalDate day, String sql, Reader<Void> reader, Object... params) {
        try {
            var connection = open(day);
            if (connection != null) query(connection, sql, reader, params);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read the history of " + day, e);
        }
    }

    private static <T> T query(Connection connection, String sql, Reader<T> reader, Object... params) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) statement.setObject(i + 1, params[i]);
            try (var rows = statement.executeQuery()) {
                return reader.read(rows);
            }
        }
    }

    private Connection open(LocalDate day) throws SQLException {
        if (state.isClosed()) throw new SQLException("The history is closed");
        var file = HistoryWriter.file(dir, day);
        if (Files.notExists(file)) {
            var moved = open.remove(day);
            if (moved != null) moved.close();
            return null;
        }
        var connection = open.get(day);
        if (connection == null) {
            if (open.size() == MAX_OPEN_DAYS) open.pollFirstEntry().getValue().close();
            connection = SqliteJournal.connectReader(file);
            open.put(day, connection);
        }
        return connection;
    }

    @Override
    public synchronized void close() throws SQLException {
        for (var connection : open.values()) connection.close();
        open.clear();
        state.close();
    }
}
