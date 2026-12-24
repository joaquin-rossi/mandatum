package mandatum.server.controller;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import mandatum.Exchange;
import mandatum.ExchangeEvent;
import mandatum.SymbolEvent;
import mandatum.server.Sse;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@Tag(name = "Events")
public class MarketController {
    @SuppressWarnings("unchecked")
    private static final Map<String, Class<? extends SymbolEvent>> SYMBOL_EVENT_TYPES =
        Arrays.stream(SymbolEvent.class.getPermittedSubclasses())
            .map(c -> (Class<? extends SymbolEvent>) c)
            .collect(Collectors.toMap(Class::getSimpleName, Function.identity()));

    private final Exchange exchange;
    private final Sse.Streams streams;

    @Operation(summary = "The symbols, and the changes in them", description = "Starts with an ExchangeStatus, which tells if the whole exchange is paused and what it announces, if anything, and a SymbolCreated per symbol, with its decimals and its currency. Then ExchangeStatus, SymbolCreated, DecimalsChanged, CurrencyChanged and PausedChanged")
    @GetMapping(path = "/exchange/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter exchangeEvents(Authentication authentication) {
        return streams.<ExchangeEvent>open(authentication, exchange::subscribe);
    }

    @Operation(summary = "The events of a symbol", description = "Starts with the book as it is. types: Trade, TopOfBook, LevelUpdated, OrderAdded, OrderExecuted, OrderModified, OrderDeleted; all when missing")
    @GetMapping(path = "/symbols/{symbol}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter symbolEvents(@PathVariable String symbol, @RequestParam(required = false) List<String> types,
                                   Authentication authentication) {
        if (types == null || types.isEmpty()) {
            return streams.<SymbolEvent>open(authentication, listener -> exchange.subscribeSymbol(symbol, listener));
        }

        Set<Class<? extends SymbolEvent>> classes = new HashSet<>();
        for (var name : types) {
            var type = SYMBOL_EVENT_TYPES.get(name);
            if (type == null) {
                throw new IllegalArgumentException("Unknown event type: " + name + ", expected one of " + SYMBOL_EVENT_TYPES.keySet());
            }
            classes.add(type);
        }
        return streams.<SymbolEvent>open(authentication, listener -> exchange.subscribeSymbol(symbol, classes, listener));
    }
}
