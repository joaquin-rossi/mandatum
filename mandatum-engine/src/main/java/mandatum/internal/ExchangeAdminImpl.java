package mandatum.internal;

import java.util.List;

import mandatum.CancelReason;
import mandatum.Currency;
import mandatum.ExchangeAdmin;

import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
class ExchangeAdminImpl implements ExchangeAdmin {
    private final ExchangeImpl exchange;

    @Override
    public void createSymbol(String symbol, int decimals, Currency currency) {
        exchange.createSymbol(symbol, decimals, currency);
    }

    @Override
    public void setDecimals(String symbol, int decimals) {
        exchange.setDecimals(symbol, decimals);
    }

    @Override
    public void setCurrency(String symbol, Currency currency) {
        exchange.setCurrency(symbol, currency);
    }

    @Override
    public void setPaused(String symbol, boolean paused) {
        exchange.setPaused(symbol, paused);
    }

    @Override
    public void setPaused(boolean paused) {
        exchange.setPaused(paused);
    }

    @Override
    public void setAnnouncement(String announcement) {
        exchange.setAnnouncement(announcement);
    }

    @Override
    public boolean cancel(String participant, String symbol, long orderId) {
        return exchange.cancel(participant, symbol, orderId, CancelReason.BY_EXCHANGE);
    }

    @Override
    public List<Long> cancelAll(String participant) {
        return exchange.cancelAll(participant, CancelReason.BY_EXCHANGE);
    }

    @Override
    public List<Long> cancelAll(String participant, String symbol) {
        return exchange.cancelAll(participant, symbol, CancelReason.BY_EXCHANGE);
    }

    @Override
    public List<Long> clear(String symbol) {
        return exchange.clear(symbol, CancelReason.BY_EXCHANGE);
    }
}
