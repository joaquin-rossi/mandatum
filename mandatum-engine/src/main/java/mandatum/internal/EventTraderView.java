package mandatum.internal;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import mandatum.TraderEvent;

class EventTraderView implements Consumer<BookEvent> {
    private final Map<String, TraderConnectionImpl> connections = new ConcurrentHashMap<>();

    boolean contains(String participant) {
        return connections.containsKey(participant);
    }

    void add(TraderConnectionImpl connection) {
        connections.put(connection.getParticipant(), connection);
    }

    void remove(TraderConnectionImpl connection) {
        connections.remove(connection.getParticipant(), connection);
    }

    @Override
    public void accept(BookEvent event) {
        TraderEventMapper.map(event, this::deliver);
    }

    private void deliver(String participant, TraderEvent event) {
        var connection = connections.get(participant);
        if (connection != null) connection.deliver(event);
    }
}
