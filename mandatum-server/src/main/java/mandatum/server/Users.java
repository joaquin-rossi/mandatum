package mandatum.server;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import jakarta.annotation.PostConstruct;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import mandatum.server.token.Callbacks;

import lombok.RequiredArgsConstructor;

// Who can sign in. The passwords are stored hashed.
@Component
@RequiredArgsConstructor
public class Users implements UserDetailsService {
    public enum Role { TRADER, ADMIN }

    public record Account(String name, List<Role> roles, boolean disabled) {}

    private final MandatumProperties properties;
    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final Callbacks onDisable = new Callbacks();

    @PostConstruct
    void create() {
        jdbc.sql("""
            CREATE TABLE IF NOT EXISTS user (
                name TEXT PRIMARY KEY,
                password TEXT NOT NULL,
                roles TEXT NOT NULL,
                disabled INTEGER NOT NULL DEFAULT 0
            )""").update();
        // Added later
        if (jdbc.sql("SELECT count(*) FROM pragma_table_info('user') WHERE name = 'disabled'").query(Integer.class).single() == 0) {
            jdbc.sql("ALTER TABLE user ADD COLUMN disabled INTEGER NOT NULL DEFAULT 0").update();
        }
        if (jdbc.sql("SELECT count(*) FROM user").query(Integer.class).single() == 0) {
            var admin = properties.admin();
            add(admin.name(), admin.password(), List.of(Role.ADMIN));
        }
    }

    // False if there is already one with that name
    public boolean add(String name, String password, List<Role> roles) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(password, "password");
        Objects.requireNonNull(roles, "roles");
        if (!name.matches("[A-Za-z0-9._-]{1,32}")) throw new IllegalArgumentException("Invalid name: use 1 to 32 letters, digits, '.', '_' or '-'");
        checkPassword(password);
        if (roles.isEmpty()) throw new IllegalArgumentException("At least one role is needed");
        return jdbc.sql("INSERT INTO user (name, password, roles) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
            .params(name, encoder.encode(password), String.join(",", roles.stream().map(Role::name).distinct().toList()))
            .update() == 1;
    }

    private static void checkPassword(String password) {
        Objects.requireNonNull(password, "password");
        if (password.isEmpty()) throw new IllegalArgumentException("The password is empty");
    }

    public List<Account> all() {
        return jdbc.sql("SELECT * FROM user ORDER BY name").query((row, i) -> account(row)).list();
    }

    public Optional<Account> find(String name) {
        return jdbc.sql("SELECT * FROM user WHERE name = ?").param(name).query((row, i) -> account(row)).optional();
    }

    private static Account account(ResultSet row) throws SQLException {
        return new Account(row.getString("name"), Arrays.stream(row.getString("roles").split(",")).map(Role::valueOf).toList(), row.getBoolean("disabled"));
    }

    public boolean hasPassword(String name, String password) {
        return encoder.matches(Objects.requireNonNull(password, "current"), loadUserByUsername(name).getPassword());
    }

    public void setPassword(String name, String password) {
        checkPassword(password);
        jdbc.sql("UPDATE user SET password = ? WHERE name = ?").params(encoder.encode(password), name).update();
    }

    public void setDisabled(String name, boolean disabled) {
        jdbc.sql("UPDATE user SET disabled = ? WHERE name = ?").params(disabled, name).update();
        if (disabled) onDisable.run(name);
    }

    // Runs the callback when the user is disabled, unless the returned action is run before
    public Runnable onDisable(String name, Runnable callback) {
        var takeBack = onDisable.add(name, callback);
        if (find(name).filter(a -> !a.disabled()).isEmpty()) onDisable.run(name);
        return takeBack;
    }

    @Override
    public UserDetails loadUserByUsername(String name) {
        return jdbc.sql("SELECT * FROM user WHERE name = ?").param(name)
            .query((row, i) -> User.withUsername(row.getString("name"))
                .password(row.getString("password"))
                .roles(row.getString("roles").split(","))
                .disabled(row.getBoolean("disabled"))
                .build())
            .optional().orElseThrow(() -> new UsernameNotFoundException(name));
    }
}
