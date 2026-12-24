package mandatum.server.controller;

import java.time.Instant;
import java.util.Objects;

import io.swagger.v3.oas.annotations.media.Schema;

import mandatum.Order;
import mandatum.Side;
import mandatum.Trigger;

record OrderRequest(
    String symbol,
    Side side,
    Long qty,
    @Schema(description = "The worst it accepts, in the smallest unit of the symbol. Only without canMake it can be missing, which means any")
    Long price,
    @Schema(description = "Whether it can trade when it enters", defaultValue = "true")
    Boolean canTake,
    @Schema(description = "Whether what does not trade when it enters stays on the book, instead of being canceled", defaultValue = "true")
    Boolean canMake,
    @Schema(description = "What has to trade when it enters, at least. Otherwise it is rejected, or canceled if it had a trigger", defaultValue = "0")
    Long minFill,
    @Schema(description = "When it is canceled if it is still open. Missing for never")
    Instant expiresAt,
    @Schema(description = "What it waits for, out of the book, before it enters. Missing to enter right away")
    TriggerRequest trigger
) {
    @Schema(description = "One of the two")
    record TriggerRequest(
        @Schema(description = "Waits for a trade at this price or higher")
        Long above,
        @Schema(description = "Waits for a trade at this price or lower")
        Long below
    ) {}

    Order order() {
        return new Order(side, Objects.requireNonNull(qty, "qty"), price, canTake == null || canTake, canMake == null || canMake, minFill == null ? 0 : minFill, expiresAt,
            trigger == null ? null : new Trigger(trigger.above(), trigger.below()));
    }
}
