package mandatum.server;

import javax.sql.DataSource;

import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import mandatum.Exchange;

@Configuration
public class DatabaseConfig {
    // The same database the exchange records its events in, for everything else. After the exchange, which
    // makes sure that no other server has it: just opening and closing it would harm the other's
    @Bean
    DataSource dataSource(MandatumProperties properties, Exchange exchange) {
        return DataSourceBuilder.create()
            .url("jdbc:sqlite:" + properties.database() + "?journal_mode=WAL&busy_timeout=5000")
            .build();
    }
}
