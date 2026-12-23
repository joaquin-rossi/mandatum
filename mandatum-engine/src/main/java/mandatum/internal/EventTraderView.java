package mandatum.internal;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import mandatum.TraderEvent;

class EventTraderView implements Consumer<BookEvent> {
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
    public void accept(BookEvent event) {
        TraderEventMapper.map(event, this::deliver);
    }

    private void deliver(String participant, TraderEvent event) {
        for (var connection : connections.getOrDefault(participant, List.of())) connection.deliver(event);
    }
}
