package mandatum.internal;

import java.nio.file.Path;
import java.time.InstantSource;
import java.util.Objects;

import mandatum.Exchange;

public final class ExchangeFactory {
    private ExchangeFactory() {}

    public static Exchange create() {
        return new ExchangeImpl();
    }

    public static Exchange open(Path file) {
        return new ExchangeImpl(Objects.requireNonNull(file, "file"), InstantSource.system());
    }
}
