package mandatum.server;

import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import mandatum.server.token.TokenAuthentication;
import mandatum.server.token.Tokens;

import lombok.RequiredArgsConstructor;

// What the clients have open. Each one ends with the token it was opened with, or, without one, when its user is disabled
@Component
@RequiredArgsConstructor
public class Connections {
    private final Tokens tokens;
    private final Users users;
    private final AtomicInteger streams = new AtomicInteger(), webSockets = new AtomicInteger();

    // authentication: null if there is none; end: to end it. The returned action has to be run once it is closed
    public Runnable openedStream(Authentication authentication, Runnable end) {
        return opened(streams, authentication, end);
    }

    public Runnable openedWebSocket(Authentication authentication, Runnable end) {
        return opened(webSockets, authentication, end);
    }

    private Runnable opened(AtomicInteger open, Authentication authentication, Runnable end) {
        open.incrementAndGet();
        var takeBack = authentication == null ? null
            : authentication instanceof TokenAuthentication t ? tokens.onEnd(t.token().id(), end) : users.onDisable(authentication.getName(), end);
        return () -> {
            open.decrementAndGet();
            if (takeBack != null) takeBack.run();
        };
    }

    public int streams() {
        return streams.get();
    }

    public int webSockets() {
        return webSockets.get();
    }
}
