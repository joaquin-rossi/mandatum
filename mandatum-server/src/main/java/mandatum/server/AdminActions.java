package mandatum.server;

import java.time.Instant;
import java.util.List;

import jakarta.annotation.PostConstruct;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

// What each admin did, and when
@Component
@RequiredArgsConstructor
public class AdminActions {
    public enum Type {
        EXCHANGE_PAUSED, EXCHANGE_RESUMED, ANNOUNCED, ANNOUNCEMENT_REMOVED,
        SYMBOL_CREATED, SYMBOL_CHANGED, SYMBOL_PAUSED, SYMBOL_RESUMED, SYMBOL_CLEARED,
        USER_CREATED, USER_DISABLED, USER_ENABLED, PASSWORD_CHANGED, ORDERS_CANCELED
    }

    // target: the symbol or the user, null if it is the exchange; detail: null if there is nothing else to say
    public record Action(long id, Instant time, String admin, Type type, String target, String detail) {}

    private final JdbcClient jdbc;

    @PostConstruct
    void create() {
        jdbc.sql("""
            CREATE TABLE IF NOT EXISTS admin_action (
                id INTEGER PRIMARY KEY,
                time INTEGER NOT NULL,
                admin TEXT NOT NULL,
                type TEXT NOT NULL,
                target TEXT,
                detail TEXT
            )""").update();
    }

    public void add(String admin, Type type, String target, String detail) {
        jdbc.sql("INSERT INTO admin_action (time, admin, type, target, detail) VALUES (?, ?, ?, ?, ?)")
            .params(Instant.now().toEpochMilli(), admin, type.name(), target, detail)
            .update();
    }

    // Newest first, those with an id before the given one
    public List<Action> before(long id, int limit) {
        return jdbc.sql("SELECT * FROM admin_action WHERE id < ? ORDER BY id DESC LIMIT ?").params(id, limit)
            .query((row, i) -> new Action(row.getLong("id"), Instant.ofEpochMilli(row.getLong("time")), row.getString("admin"),
                Type.valueOf(row.getString("type")), row.getString("target"), row.getString("detail")))
            .list();
    }
}
