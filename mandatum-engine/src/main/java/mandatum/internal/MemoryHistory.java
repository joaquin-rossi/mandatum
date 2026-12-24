package mandatum.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Stream;

import mandatum.Candle;
import mandatum.EventFilter;
import mandatum.ExchangeHistory;
import mandatum.OrderDetails;
import mandatum.OwnTrade;
import mandatum.Position;
import mandatum.Side;
import mandatum.SymbolParticipant;
import mandatum.TradeDetails;
import mandatum.TradeReport;
import mandatum.TraderEvent;

class MemoryHistory implements ExchangeHistory {
    private record TradeHistory(Instant time, BookEvent.Matched match) {}

    private final Map<Long, OrderHistory> orders = new ConcurrentHashMap<>();
    private final Map<Long, TradeHistory> trades = new ConcurrentHashMap<>();
    // Oldest first; guarded by the list itself
    private final Map<String, List<Long>> tradesBySymbol = new ConcurrentHashMap<>();
    private final Map<String, List<OrderDetails.Change>> eventsByParticipant = new ConcurrentHashMap<>();
    // By participant and symbol
    private final Map<String, Map<String, Long>> positions = new ConcurrentHashMap<>();
    private volatile long lastSeq = -1;

    long lastSeq() {
        return lastSeq;
    }

    // By one thread at a time
    void add(Instant time, BookEvent event) {
        if (!HistoryTables.includes(event)) return;
        long seq = lastSeq + 1;
        if (event instanceof BookEvent.Matched m) {
            trades.put(m.tradeId(), new TradeHistory(time, m));
            append(tradesBySymbol, m.symbol(), m.tradeId());
            addPosition(m.buyer().participant(), m.symbol(), m.fill().qty());
            addPosition(m.seller().participant(), m.symbol(), -m.fill().qty());
        }
        TraderEventMapper.map(event, (participant, e) -> add(seq, time, participant, e));
        lastSeq = seq;
    }

    private void add(long seq, Instant time, String participant, TraderEvent event) {
        var change = new OrderDetails.Change(seq, time, event);
        OrderHistory.startedBy(participant, event).ifPresent(h -> orders.put(event.orderId(), h));
        var history = orders.get(event.orderId());
        if (history != null && history.includes(participant, event)) {
            history.add(change);
        }
        append(eventsByParticipant, participant, change);
    }

    private void addPosition(String participant, String symbol, long qty) {
        positions.computeIfAbsent(participant, p -> new ConcurrentHashMap<>()).merge(symbol, qty, Long::sum);
    }

    private static <T> void append(Map<String, List<T>> lists, String key, T item) {
        var list = lists.computeIfAbsent(key, k -> new ArrayList<>());
        synchronized (list) {
            list.add(item);
        }
    }

    private static <T> List<T> last(Map<String, List<T>> lists, String key, int limit) {
        var list = lists.get(key);
        if (list == null) return List.of();
        synchronized (list) {
            return List.copyOf(list.subList(Math.max(0, list.size() - limit), list.size())).reversed();
        }
    }

    @Override
    public Optional<OrderDetails> order(String participant, long orderId) {
        return Optional.ofNullable(orders.get(orderId))
            .filter(o -> o.belongsTo(participant))
            .map(OrderHistory::details);
    }

    @Override
    public Optional<String> participant(long orderId) {
        return Optional.ofNullable(orders.get(orderId)).map(OrderHistory::getParticipant);
    }

    @Override
    public List<TraderEvent.Open> openOrders(String participant) {
        return orders.values().stream()
            .filter(o -> o.belongsTo(participant))
            .flatMap(o -> o.open().stream())
            .sorted(Comparator.comparingLong(TraderEvent.Open::orderId))
            .toList();
    }

    @Override
    public List<SymbolParticipant> participants(String symbol) {
        var names = Stream.concat(positions.keySet().stream(), orders.values().stream().map(OrderHistory::getParticipant)).distinct().sorted();
        return names.map(name -> {
            var open = openOrders(name).stream().filter(o -> o.symbol().equals(symbol)).toList();
            return new SymbolParticipant(name, open.size(), left(open, Side.BUY), left(open, Side.SELL), positions.getOrDefault(name, Map.of()).getOrDefault(symbol, 0L));
        }).filter(p -> p.orders() > 0 || p.position() != 0).toList();
    }

    private static long left(List<TraderEvent.Open> orders, Side side) {
        return orders.stream().filter(o -> o.order().side() == side).mapToLong(o -> o.order().qty()).sum();
    }

    @Override
    public List<Position> positions(String participant) {
        return positions.getOrDefault(participant, Map.of()).entrySet().stream()
            .filter(p -> p.getValue() != 0)
            .map(p -> new Position(p.getKey(), p.getValue()))
            .sorted(Comparator.comparing(Position::symbol))
            .toList();
    }

    @Override
    public Optional<TradeDetails> trade(String participant, long tradeId) {
        return Optional.ofNullable(trades.get(tradeId)).map(t -> t.match().details(t.time(), participant));
    }

    @Override
    public Optional<TradeReport> trade(long tradeId) {
        return Optional.ofNullable(trades.get(tradeId)).map(t -> t.match().report(t.time()));
    }

    @Override
    public List<OwnTrade> ownTrades(String participant, String symbol, Instant from, int limit) {
        return last(tradesBySymbol, symbol, Integer.MAX_VALUE).stream()
            .map(trades::get)
            .filter(t -> has(t, participant) && !t.time().isBefore(from))
            .limit(limit)
            .map(t -> t.match().own(t.time(), participant))
            .toList();
    }

    @Override
    public void ownTrades(String participant, LocalDate day, Consumer<OwnTrade> consumer) {
        of(day).filter(t -> has(t, participant)).forEach(t -> consumer.accept(t.match().own(t.time(), participant)));
    }

    private static boolean has(TradeHistory trade, String participant) {
        return Stream.of(trade.match().maker(), trade.match().taker()).anyMatch(o -> o.participant().equals(participant));
    }

    @Override
    public List<TradeDetails> trades(String participant, String symbol, int limit) {
        return last(tradesBySymbol, symbol, limit).stream()
            .flatMap(id -> trade(participant, id).stream())
            .toList();
    }

    @Override
    public List<Candle> candles(String symbol, Duration interval, Instant from) {
        var start = Candles.start(from, interval);
        var each = last(tradesBySymbol, symbol, Integer.MAX_VALUE).reversed().stream()
            .map(trades::get)
            .filter(t -> !t.time().isBefore(start))
            .map(t -> Candles.of(t.time(), t.match()))
            .toList();
        return Candles.join(each, interval);
    }

    @Override
    public List<OrderDetails.Change> events(String participant, EventFilter filter, long before, int limit) {
        return last(eventsByParticipant, participant, Integer.MAX_VALUE).stream()
            .filter(c -> c.id() < before && filter.includes(c.event()))
            .limit(limit)
            .toList();
    }

    @Override
    public List<OrderDetails.Change> eventsAfter(String participant, long after, int limit) {
        if (after > lastSeq) throw new IllegalArgumentException("There is no event " + after);
        return last(eventsByParticipant, participant, Integer.MAX_VALUE).reversed().stream()
            .filter(c -> c.id() > after)
            .limit(limit)
            .toList();
    }

    @Override
    public void trades(LocalDate day, Consumer<TradeReport> consumer) {
        of(day).forEach(t -> consumer.accept(t.match().report(t.time())));
    }

    private Stream<TradeHistory> of(LocalDate day) {
        return trades.values().stream()
            .filter(t -> HistoryWriter.day(t.time()).equals(day))
            .sorted(Comparator.comparingLong(t -> t.match().tradeId()));
    }
}
