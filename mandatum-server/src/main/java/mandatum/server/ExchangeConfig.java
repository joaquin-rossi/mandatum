package mandatum.server;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import mandatum.ExchangeAdmin;
import mandatum.ExchangeHistory;
import mandatum.Exchange;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Configuration
public class ExchangeConfig {
    @Bean
    Exchange exchange(MandatumProperties properties) {
        var file = properties.database();
        log.info("Database: {}", file);
        return Exchange.open(file);
    }

    @Bean
    ExchangeAdmin exchangeAdmin(Exchange exchange) {
        return exchange.admin();
    }

    @Bean
    ExchangeHistory exchangeHistory(Exchange exchange) {
        return exchange.history();
    }
}
