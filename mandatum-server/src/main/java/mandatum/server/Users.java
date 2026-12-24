package mandatum.server;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import jakarta.annotation.PostConstruct;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

// Who can sign in. The passwords are stored hashed.
@Component
@RequiredArgsConstructor
public class Users implements UserDetailsService {
    public enum Role { TRADER, ADMIN }

    public record Account(String name, List<Role> roles) {}

    private final MandatumProperties properties;
    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;

    @PostConstruct
    void create() {
        jdbc.sql("""
            CREATE TABLE IF NOT EXISTS user (
                name TEXT PRIMARY KEY,
                password TEXT NOT NULL,
                roles TEXT NOT NULL
            )""").update();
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
        if (password.isEmpty()) throw new IllegalArgumentException("The password is empty");
        if (roles.isEmpty()) throw new IllegalArgumentException("At least one role is needed");
        return jdbc.sql("INSERT INTO user (name, password, roles) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
            .params(name, encoder.encode(password), String.join(",", roles.stream().map(Role::name).distinct().toList()))
            .update() == 1;
    }

    public List<Account> all() {
        return jdbc.sql("SELECT name, roles FROM user ORDER BY name")
            .query((row, i) -> new Account(row.getString("name"), Arrays.stream(row.getString("roles").split(",")).map(Role::valueOf).toList()))
            .list();
    }

    @Override
    public UserDetails loadUserByUsername(String name) {
        return jdbc.sql("SELECT * FROM user WHERE name = ?").param(name)
            .query((row, i) -> User.withUsername(row.getString("name"))
                .password(row.getString("password"))
                .roles(row.getString("roles").split(","))
                .build())
            .optional().orElseThrow(() -> new UsernameNotFoundException(name));
    }
}
