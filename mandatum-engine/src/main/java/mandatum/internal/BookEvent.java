package mandatum.internal;

import java.time.Instant;
import java.util.stream.Stream;

import mandatum.CancelReason;
import mandatum.Order;
import mandatum.OwnTrade;
import mandatum.PriceQty;
import mandatum.RejectReason;
import mandatum.Side;
import mandatum.TradeDetails;
import mandatum.TradeReport;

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
        Side takerSide,
        MatchedOrder maker,
        MatchedOrder taker
    ) implements BookEvent {
        MatchedOrder buyer() {
            return takerSide == Side.BUY ? taker : maker;
        }

        MatchedOrder seller() {
            return takerSide == Side.BUY ? maker : taker;
        }

        TradeReport report(Instant time) {
            return new TradeReport(tradeId, time, symbol, fill, takerSide, buyer().participant(), buyer().orderId(), seller().participant(), seller().orderId());
        }

        // As the participant can see it: only with their own orders
        TradeDetails details(Instant time, String participant) {
            var own = Stream.of(maker, taker)
                .filter(o -> o.participant().equals(participant))
                .map(MatchedOrder::orderId)
                .toList();
            return new TradeDetails(tradeId, symbol, fill, takerSide, time, own);
        }

        // Of the participant, who is one of the two. Nobody trades with themselves
        OwnTrade own(Instant time, String participant) {
            boolean isTaker = taker.participant().equals(participant);
            boolean isBuyer = isTaker == (takerSide == Side.BUY);
            return new OwnTrade(tradeId, time, symbol, (isTaker ? taker : maker).orderId(), isBuyer ? Side.BUY : Side.SELL, fill, isTaker);
        }
    }

    // It is on the book, or waiting if it has a trigger. order: its current terms, where the qty is what is left
    record Opened(
        String symbol,
        String participant,
        long orderId,
        Order order
    ) implements BookEvent {
    }

    // Its trigger fired, so it enters
    record Triggered(
        String symbol,
        String participant,
        long orderId
    ) implements BookEvent {
    }

    // onBook: false if it was waiting or entering. It is only known when it happens, not in the history
    record Reduced(
        String symbol,
        String participant,
        long orderId,
        long remaining,
        boolean onBook
    ) implements BookEvent {
    }

    // It enters again with these terms, unless it was waiting
    record Replaced(
        String symbol,
        String participant,
        long orderId,
        long remaining,
        Long price,
        boolean onBook
    ) implements BookEvent {
    }

    record Canceled(
        String symbol,
        String participant,
        long orderId,
        long remaining,
        CancelReason reason,
        boolean onBook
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

    record ReplaceRejected(
        String symbol,
        String participant,
        long orderId,
        Long newQty,
        Long newPrice,
        RejectReason reason
    ) implements BookEvent {
    }
}
