package mandatum.internal;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import mandatum.TraderUpdate;

class EventTraderView implements EventDispatcher.BookListener {
    private final Map<String, List<TraderConnectionImpl>> connections = new ConcurrentHashMap<>();

    void add(TraderConnectionImpl connection) {
        connections.compute(connection.getParticipant(), (p, all) -> {
            if (all == null) all = new CopyOnWriteArrayList<>();
            all.add(connection);
            return all;
        });
    }

    void remove(TraderConnectionImpl connection) {
        connections.computeIfPresent(connection.getParticipant(), (p, all) -> {
            all.remove(connection);
            return all.isEmpty() ? null : all;
        });
    }

    @Override
    public void accept(long seq, Instant time, BookEvent event) {
        TraderEventMapper.map(event, (participant, e) -> {
            var update = new TraderUpdate(seq, time, e);
            for (var connection : connections.getOrDefault(participant, List.of())) connection.deliver(update);
        });
    }
}
