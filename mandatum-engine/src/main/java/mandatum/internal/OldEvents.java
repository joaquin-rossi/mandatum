package mandatum.internal;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import mandatum.CancelReason;
import mandatum.Order;
import mandatum.PriceQty;
import mandatum.RejectReason;
import mandatum.Side;

// Until version 6 there was a single table with every event, in the same file as the rest
final class OldEvents {
    interface Consumer {
        void accept(long id, Instant time, BookEvent event) throws SQLException;
    }

    private static final String SYMBOL_CREATED = "SymbolCreated";

    private OldEvents() {}

    static List<String> symbols(Connection connection) throws SQLException {
        var symbols = new ArrayList<String>();
        try (var statement = connection.createStatement();
             var row = statement.executeQuery("SELECT symbol FROM event WHERE type = '" + SYMBOL_CREATED + "' ORDER BY id")) {
            while (row.next()) symbols.add(row.getString("symbol"));
        }
        return symbols;
    }

    static void read(Connection connection, Consumer consumer) throws SQLException {
        try (var statement = connection.createStatement();
             var row = statement.executeQuery("SELECT * FROM event WHERE type <> '" + SYMBOL_CREATED + "' ORDER BY id")) {
            while (row.next()) consumer.accept(row.getLong("id"), Instant.parse(row.getString("time")), event(row));
        }
    }

    private static BookEvent event(ResultSet row) throws SQLException {
        var symbol = row.getString("symbol");
        var participant = row.getString("participant");
        long orderId = row.getLong("order_id");
        long remaining = row.getLong("remaining");
        var type = row.getString("type");
        return switch (type) {
            case "Submitted" -> new BookEvent.Submitted(symbol, participant, orderId, new Order(side(row), priceQty(row)));
            case "Matched" -> new BookEvent.Matched(symbol, row.getLong("trade_id"), priceQty(row), side(row),
                new BookEvent.MatchedOrder(row.getString("book_participant"), row.getLong("book_order_id"), row.getLong("book_remaining")),
                new BookEvent.MatchedOrder(participant, orderId, remaining));
            case "Rested" -> new BookEvent.Opened(symbol, participant, orderId, new Order(side(row), priceQty(row)));
            case "Reduced" -> new BookEvent.Reduced(symbol, participant, orderId, remaining, true);
            case "Canceled" -> new BookEvent.Canceled(symbol, participant, orderId, remaining, cancelReason(row), true);
            case "Rejected" -> new BookEvent.Rejected(symbol, participant, orderId, new Order(side(row), priceQty(row)), reason(row));
            case "CancelRejected" -> new BookEvent.CancelRejected(symbol, participant, orderId, reason(row));
            case "ReduceRejected" -> new BookEvent.ReduceRejected(symbol, participant, orderId, remaining, reason(row));
            default -> throw new SQLException("Unknown event type: " + type);
        };
    }

    private static Side side(ResultSet row) throws SQLException {
        return Side.valueOf(row.getString("side"));
    }

    private static PriceQty priceQty(ResultSet row) throws SQLException {
        return new PriceQty(row.getLong("price"), row.getLong("qty"));
    }

    // The first version did not record it
    private static CancelReason cancelReason(ResultSet row) throws SQLException {
        var reason = row.getString("reason");
        return reason == null ? CancelReason.REQUESTED : CancelReason.valueOf(reason);
    }

    private static RejectReason reason(ResultSet row) throws SQLException {
        return RejectReason.valueOf(row.getString("reason"));
    }
}
