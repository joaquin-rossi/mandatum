package mandatum.internal;

import java.time.Instant;
import java.util.stream.Stream;

import mandatum.CancelReason;
import mandatum.Order;
import mandatum.PriceQty;
import mandatum.RejectReason;
import mandatum.Side;
import mandatum.TradeDetails;

sealed interface BookEvent {
    String symbol();

    record Submitted(
        String symbol,
        String participant,
        long orderId,
        Order order
    ) implements BookEvent {
    }

    record MatchedOrder(
        String participant,
        long orderId,
        long remaining
    ) {
    }

    record Matched(
        String symbol,
        long tradeId,
        PriceQty fill,
        Side aggressorSide,
        MatchedOrder bookOrder,
        MatchedOrder incomingOrder
    ) implements BookEvent {
        MatchedOrder buyer() {
            return aggressorSide == Side.BUY ? incomingOrder : bookOrder;
        }

        MatchedOrder seller() {
            return aggressorSide == Side.BUY ? bookOrder : incomingOrder;
        }

        // As the participant can see it: only with their own orders
        TradeDetails details(Instant time, String participant) {
            var own = Stream.of(bookOrder, incomingOrder)
                .filter(o -> o.participant().equals(participant))
                .map(MatchedOrder::orderId)
                .toList();
            return new TradeDetails(tradeId, symbol, fill, aggressorSide, time, own);
        }
    }

    record Rested(
        String symbol,
        String participant,
        long orderId,
        Side side,
        PriceQty order
    ) implements BookEvent {
    }

    record Reduced(
        String symbol,
        String participant,
        long orderId,
        long remaining
    ) implements BookEvent {
    }

    record Canceled(
        String symbol,
        String participant,
        long orderId,
        long remaining,
        CancelReason reason
    ) implements BookEvent {
    }

    // qty 0 means the level was removed; bestBid and bestAsk are the ones after the operation
    record LevelChanged(
        String symbol,
        Side side,
        long price,
        long qty,
        PriceQty bestBid,
        PriceQty bestAsk
    ) implements BookEvent {
    }

    record Rejected(
        String symbol,
        String participant,
        long orderId,
        Order order,
        RejectReason reason
    ) implements BookEvent {
    }

    record CancelRejected(
        String symbol,
        String participant,
        long orderId,
        RejectReason reason
    ) implements BookEvent {
    }

    record ReduceRejected(
        String symbol,
        String participant,
        long orderId,
        long newQty,
        RejectReason reason
    ) implements BookEvent {
    }
}
