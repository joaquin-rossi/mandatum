package mandatum.internal;

import mandatum.ExchangeAdmin;

import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
class ExchangeAdminImpl implements ExchangeAdmin {
    private final ExchangeImpl exchange;

    @Override
    public void createSymbol(String symbol) {
        exchange.createSymbol(symbol);
    }
}
