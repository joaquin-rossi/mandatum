package mandatum.server.token;

import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

import lombok.RequiredArgsConstructor;

// Keeps the valid tokens across restarts. Only their hashes are stored, so they cannot be used to sign in.
@Component
@RequiredArgsConstructor
class TokenStore {
    private final JdbcClient jdbc;

    @PostConstruct
    void create() {
        jdbc.sql("""
            CREATE TABLE IF NOT EXISTS token (
                hash TEXT PRIMARY KEY,
                user_name TEXT NOT NULL,
                roles TEXT NOT NULL,
                expires_at INTEGER NOT NULL
            )""").update();
        // Added later
        if (jdbc.sql("SELECT count(*) FROM pragma_table_info('token') WHERE name = 'created_at'").query(Integer.class).single() == 0) {
            jdbc.sql("ALTER TABLE token ADD COLUMN name TEXT").update();
            jdbc.sql("ALTER TABLE token ADD COLUMN created_at INTEGER NOT NULL DEFAULT 0").update();
        }
    }

    // Also forgets the expired ones
    List<Tokens.Token> load() {
        jdbc.sql("DELETE FROM token WHERE expires_at <= ?").param(Instant.now().toEpochMilli()).update();
        return jdbc.sql("SELECT * FROM token")
            .query((row, i) -> new Tokens.Token(row.getString("hash"), row.getString("user_name"),
                List.of(row.getString("roles").split(",")), row.getString("name"), Instant.ofEpochMilli(row.getLong("created_at")), Instant.ofEpochMilli(row.getLong("expires_at"))))
            .list();
    }

    void insert(Tokens.Token token) {
        jdbc.sql("INSERT INTO token (hash, user_name, roles, name, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?)")
            .params(token.id(), token.user(), String.join(",", token.roles()), token.name(), token.createdAt().toEpochMilli(), token.expiresAt().toEpochMilli())
            .update();
    }

    void delete(String id) {
        jdbc.sql("DELETE FROM token WHERE hash = ?").param(id).update();
    }
}
