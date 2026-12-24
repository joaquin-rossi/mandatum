package mandatum.server.controller;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;

import mandatum.Exchange;
import mandatum.TraderUpdate;
import mandatum.server.EventJson;
import mandatum.server.Sse;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
public class TraderController {
    private final Exchange exchange;
    private final Sse.Streams streams;
    private final EventJson json;

    @GetMapping(path = "/trader/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Tag(name = "Events")
    @Operation(summary = "The trader's events", description = """
        Starts with an Open event per open order, and a Live event when they are all sent. To resume, send the id of the
        last event received in the Last-Event-ID header (browsers do it by themselves) or in after: instead of the Open
        events it starts with those that were missed. 400 if there is no such event, 410 if its day was deleted.
        The /trader WebSocket sends the same events, and takes after too. Each message, in both directions, is a JSON
        object with a type: Submit, Cancel, CancelAll, Reduce or Replace, with the fields of the REST operations and an
        optional requestId, which comes back in the result.""")
    public SseEmitter traderEvents(@RequestParam(required = false) Long after, @RequestHeader(name = "Last-Event-ID", required = false) Long lastEventId,
                                   @Parameter(hidden = true) Authentication authentication) {
        var last = lastEventId != null ? lastEventId : after;
        // To fail before the response starts
        if (last != null) exchange.history().eventsAfter(authentication.getName(), last, 1);
        return streams.<TraderUpdate>open(authentication, this::format, sse -> {
            var connection = exchange.connectTrader(authentication.getName());
            // Nothing is sent until the request ends, and there may be a lot missing
            Thread.startVirtualThread(() -> {
                try {
                    connection.follow(last, sse.waitingHere());
                } catch (RuntimeException e) {
                    sse.end();
                }
            });
            return connection::disconnect;
        });
    }

    private SseEmitter.SseEventBuilder format(TraderUpdate update) {
        var event = SseEmitter.event().name(EventJson.type(update)).data(json.toJson(update));
        return update.id() == null ? event : event.id(update.id().toString());
    }
}
