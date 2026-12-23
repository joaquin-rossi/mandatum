package mandatum.server;

import java.io.IOException;
import java.nio.file.Files;

import javax.sql.DataSource;

import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DatabaseConfig {
    // The same database the exchange records its events in, for everything else
    @Bean
    DataSource dataSource(MandatumProperties properties) throws IOException {
        var file = properties.database();
        Files.createDirectories(file.getParent());
        return DataSourceBuilder.create()
            .url("jdbc:sqlite:" + file + "?journal_mode=WAL&busy_timeout=5000")
            .build();
    }
}
