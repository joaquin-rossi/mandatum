package mandatum.internal;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;

class BookLevel {
    private final LinkedHashMap<Long, BookOrder> queue = new LinkedHashMap<>();
    private long totalQty = 0;

    public void add(BookOrder o) {
        queue.put(o.getOrderId(), o);
        totalQty += o.getRemaining();
    }

    public void remove(BookOrder o) {
        queue.remove(o.getOrderId());
        totalQty -= o.getRemaining();
    }

    public void decrease(BookOrder o, long qty) {
        o.setRemaining(o.getRemaining() - qty);
        totalQty -= qty;
    }

    public Collection<BookOrder> orders() {
        return Collections.unmodifiableCollection(queue.values());
    }

    public BookOrder first() {
        return queue.values().iterator().next();
    }

    public boolean isEmpty() {
        return queue.isEmpty();
    }

    public long totalQty() {
        return totalQty;
    }
}
