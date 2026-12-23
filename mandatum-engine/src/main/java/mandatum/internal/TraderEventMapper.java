package mandatum.internal;

import java.util.function.BiConsumer;

import mandatum.TraderEvent;

// The trader events of a book event, each with the participant it belongs to
final class TraderEventMapper {
    private TraderEventMapper() {}

    static void map(BookEvent event, BiConsumer<String, TraderEvent> consumer) {
        switch (event) {
            case BookEvent.Submitted e -> consumer.accept(e.participant(), new TraderEvent.Submitted(e.symbol(), e.orderId(), e.order()));
            case BookEvent.Matched e -> {
                consumer.accept(e.bookOrder().participant(), filled(e, e.bookOrder()));
                consumer.accept(e.incomingOrder().participant(), filled(e, e.incomingOrder()));
            }
            case BookEvent.Reduced e -> consumer.accept(e.participant(), new TraderEvent.Reduced(e.symbol(), e.orderId(), e.remaining()));
            case BookEvent.Canceled e -> consumer.accept(e.participant(), new TraderEvent.Canceled(e.symbol(), e.orderId(), e.remaining(), e.reason()));
            case BookEvent.Rejected e -> consumer.accept(e.participant(), new TraderEvent.Rejected(e.symbol(), e.orderId(), e.order(), e.reason()));
            case BookEvent.CancelRejected e -> consumer.accept(e.participant(), new TraderEvent.CancelRejected(e.symbol(), e.orderId(), e.reason()));
            case BookEvent.ReduceRejected e -> consumer.accept(e.participant(), new TraderEvent.ReduceRejected(e.symbol(), e.orderId(), e.newQty(), e.reason()));
            default -> {}
        }
    }

    private static TraderEvent.Filled filled(BookEvent.Matched e, BookEvent.MatchedOrder order) {
        return new TraderEvent.Filled(e.symbol(), order.orderId(), e.tradeId(), e.fill(), order.remaining());
    }
}
