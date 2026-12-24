package mandatum.internal;

import mandatum.ExchangeAdmin;

import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
class ExchangeAdminImpl implements ExchangeAdmin {
    private final ExchangeImpl exchange;

    @Override
    public void createSymbol(String symbol, int decimals) {
        exchange.createSymbol(symbol, decimals);
    }

    @Override
    public void setDecimals(String symbol, int decimals) {
        exchange.setDecimals(symbol, decimals);
    }

    @Override
    public void setPaused(String symbol, boolean paused) {
        exchange.setPaused(symbol, paused);
    }
}
