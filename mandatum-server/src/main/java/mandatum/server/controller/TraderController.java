package mandatum.server.controller;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import mandatum.Exchange;
import mandatum.TraderEvent;
import mandatum.server.Sse;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
public class TraderController {
    private final Exchange exchange;
    private final Sse.Streams streams;

    // The trader's events, starting with an Open event per order on the book; read only, unlike /trader
    @GetMapping(path = "/trader/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter traderEvents(Authentication authentication) {
        return streams.<TraderEvent>open(authentication, listener -> {
            var connection = exchange.connectTrader(authentication.getName());
            connection.subscribe(listener);
            return connection::disconnect;
        });
    }
}
