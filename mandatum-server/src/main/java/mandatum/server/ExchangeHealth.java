package mandatum.server;

import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.stereotype.Component;

import mandatum.Exchange;

import lombok.RequiredArgsConstructor;

// Down after a failed write, when the exchange takes no more orders
@Component
@RequiredArgsConstructor
public class ExchangeHealth extends AbstractHealthIndicator {
    private final Exchange exchange;

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        exchange.check();
        builder.up();
    }
}
