package mandatum.internal;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

import mandatum.TraderEvent;

class EventTraderView implements BiConsumer<Instant, BookEvent> {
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
    public void accept(Instant time, BookEvent event) {
        TraderEventMapper.map(event, this::deliver);
    }

    private void deliver(String participant, TraderEvent event) {
        for (var connection : connections.getOrDefault(participant, List.of())) connection.deliver(event);
    }
}
