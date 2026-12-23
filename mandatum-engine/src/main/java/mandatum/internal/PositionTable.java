package mandatum.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import mandatum.Position;

// The net position of each participant in each symbol, updated in the same transaction as the events
class PositionTable {
    private static final String CREATE = """
        CREATE TABLE IF NOT EXISTS position (
            participant TEXT NOT NULL,
            symbol TEXT NOT NULL,
            qty INTEGER NOT NULL,
            PRIMARY KEY (participant, symbol)
        ) WITHOUT ROWID""";
    private static final String ADD = "INSERT INTO position VALUES (?, ?, ?) ON CONFLICT DO UPDATE SET qty = qty + excluded.qty";

    private final PreparedStatement add;

    PositionTable(Connection connection) throws SQLException {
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
            add(m.buyer().participant(), m.symbol(), m.fill().qty());
            add(m.seller().participant(), m.symbol(), -m.fill().qty());
        }
    }

    private void add(String participant, String symbol, long qty) throws SQLException {
        add.setString(1, participant);
        add.setString(2, symbol);
        add.setLong(3, qty);
        add.executeUpdate();
    }

    static List<Position> read(ResultSet rows) throws SQLException {
        var positions = new ArrayList<Position>();
        while (rows.next()) positions.add(new Position(rows.getString("symbol"), rows.getLong("qty")));
        return positions;
    }
}
