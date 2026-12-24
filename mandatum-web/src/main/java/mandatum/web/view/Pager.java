package mandatum.web.view;

import java.util.List;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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

    // For a list that is read from a position on: starts has that of each page after the first one, up to the current one.
    // So a page is always the same, whatever happens afterwards, and it is known which one is before it.
    // next: where the following page starts, null if there is none
    public static Pager of(List<Long> starts, Long next, Function<List<Long>, String> url) {
        return new Pager(starts.size() + 1, null, starts.isEmpty() ? null : url.apply(starts.subList(0, starts.size() - 1)),
            next == null ? null : url.apply(Stream.concat(starts.stream(), Stream.of(next)).toList()));
    }

    // name: the parameter's
    public static String param(String name, List<Long> starts) {
        return starts.isEmpty() ? "" : name + "=" + starts.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    public static String param(String name, int page) {
        return page > 1 ? name + "=" + page : "";
    }

    // Without the empty ones
    public static String url(String path, String... params) {
        var query = Stream.of(params).filter(p -> !p.isEmpty()).collect(Collectors.joining("&"));
        return query.isEmpty() ? path : path + "?" + query;
    }

    public boolean isNeeded() {
        return previous != null || next != null;
    }
}
