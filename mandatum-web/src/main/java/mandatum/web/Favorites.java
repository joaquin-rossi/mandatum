package mandatum.web;

import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

import lombok.RequiredArgsConstructor;

// The symbols that each user wants first
@Component
@RequiredArgsConstructor
public class Favorites {
    private final JdbcClient jdbc;

    @PostConstruct
    void create() {
        jdbc.sql("""
            CREATE TABLE IF NOT EXISTS favorite_symbol (
                user_name TEXT NOT NULL,
                symbol TEXT NOT NULL,
                PRIMARY KEY (user_name, symbol)
            )""").update();
    }

    public Set<String> of(String user) {
        return jdbc.sql("SELECT symbol FROM favorite_symbol WHERE user_name = ?").param(user).query(String.class).set();
    }

    public void set(String user, String symbol, boolean favorite) {
        jdbc.sql(favorite ? "INSERT INTO favorite_symbol VALUES (?, ?) ON CONFLICT DO NOTHING" : "DELETE FROM favorite_symbol WHERE user_name = ? AND symbol = ?")
            .params(user, symbol).update();
    }
}
