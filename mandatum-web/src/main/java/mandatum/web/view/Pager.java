package mandatum.web.view;

import java.util.List;
import java.util.function.IntFunction;

// The links to the pages next to the current one; null where there is none. pages: null if it is not known
public record Pager(int page, Integer pages, String previous, String next) {
    public record Paged<T>(List<T> items, Pager pager) {}

    // url: of a page, the first being 1. A page after the last one is the last, as lists get shorter
    public static <T> Paged<T> of(List<T> items, int page, int size, IntFunction<String> url) {
        int pages = Math.max(1, Math.ceilDiv(items.size(), size));
        int shown = Math.clamp(page, 1, pages);
        return new Paged<>(items.stream().skip((shown - 1L) * size).limit(size).toList(),
            new Pager(shown, pages, shown > 1 ? url.apply(shown - 1) : null, shown < pages ? url.apply(shown + 1) : null));
    }

    public boolean isNeeded() {
        return previous != null || next != null;
    }
}
