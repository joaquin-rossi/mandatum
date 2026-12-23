package mandatum.server;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("mandatum")
public record MandatumProperties(
    List<User> users,
    Duration tokenTtl,
    // Where the database is
    Path dataDir
) {
    public MandatumProperties {
        if (tokenTtl == null) tokenTtl = Duration.ofMinutes(30);
        if (dataDir == null) dataDir = Path.of("data/server");
    }

    public Path database() {
        return dataDir.toAbsolutePath().resolve("mandatum-server.db");
    }

    public record User(
        String name,
        String password,
        List<String> roles
    ) {}
}
