package mandatum.web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.config.SessionRepositoryCustomizer;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;

@Configuration
public class DatabaseConfig {
    // Holds the web sessions, access tokens included, so only the server's user may read it
    @Bean
    DataSource dataSource(@Value("${mandatum.data-dir}") Path dataDir) throws IOException {
        var directory = dataDir.toAbsolutePath();
        Files.createDirectories(directory);
        if (Files.getFileStore(directory).supportsFileAttributeView(PosixFileAttributeView.class)) {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        }
        // synchronous=NORMAL: sessions are written on every request and need not wait for the disk
        return DataSourceBuilder.create()
            .url("jdbc:sqlite:" + directory.resolve("mandatum-web.db")
                + "?journal_mode=WAL&busy_timeout=5000&synchronous=NORMAL&foreign_keys=true")
            .build();
    }

    // Two requests of the same session may add the same attribute at once
    @Bean
    SessionRepositoryCustomizer<JdbcIndexedSessionRepository> upsertAttributes() {
        return repository -> repository.setCreateSessionAttributeQuery("""
            INSERT INTO %TABLE_NAME%_ATTRIBUTES (SESSION_PRIMARY_ID, ATTRIBUTE_NAME, ATTRIBUTE_BYTES)
            VALUES (?, ?, ?)
            ON CONFLICT (SESSION_PRIMARY_ID, ATTRIBUTE_NAME) DO UPDATE SET ATTRIBUTE_BYTES = excluded.ATTRIBUTE_BYTES
            """);
    }
}
