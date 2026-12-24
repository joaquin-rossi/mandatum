package mandatum.internal;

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
}
