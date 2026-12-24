package mandatum.server;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("mandatum")
public record MandatumProperties(
    Admin admin,
    Duration tokenTtl,
    Path dataDir
) {
    public MandatumProperties {
        if (tokenTtl == null) tokenTtl = Duration.ofMinutes(30);
        if (dataDir == null) dataDir = Path.of("data/server");
    }

    public Path database() {
        return dataDir.toAbsolutePath().resolve("mandatum-server.db");
    }

    // The first user, created when there is none
    public record Admin(String name, String password) {}
}
