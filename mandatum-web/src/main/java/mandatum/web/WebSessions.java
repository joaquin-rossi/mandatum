package mandatum.web;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import mandatum.web.client.MandatumClient;
import mandatum.web.client.TraderEvents;

import lombok.RequiredArgsConstructor;

// Ties the mandatum-server token to the web session: an expired token ends the session, and signing
// out revokes the token. A session that is just abandoned needs nothing: its token expires.
@Component
@RequiredArgsConstructor
public class WebSessions implements HandlerInterceptor, LogoutHandler {
    public record Ended(String token) {}

    private final MandatumClient server;
    private final RequestCache requestCache;
    private final ApplicationEventPublisher events;
    // Of sessions that go on until their next request
    private final Set<String> rejected = ConcurrentHashMap.newKeySet();

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
        if (request.getUserPrincipal() instanceof Authentication auth
                && auth.getPrincipal() instanceof WebUser user && (user.isExpired() || rejected.contains(user.getToken()))) {
            end(request, user);
            requestCache.saveRequest(request, response);
            response.sendRedirect(request.getContextPath() + "/login?expired");
            return false;
        }
        return true;
    }

    @EventListener
    void rejected(TraderEvents.TokenRejected event) {
        rejected.add(event.token());
        events.publishEvent(new Ended(event.token()));
    }

    // Spring Security invalidates the session afterwards
    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof WebUser user) revoke(user);
    }

    public void end(HttpServletRequest request, WebUser user) {
        revoke(user);
        var session = request.getSession(false);
        if (session != null) session.invalidate();
    }

    private void revoke(WebUser user) {
        events.publishEvent(new Ended(user.getToken()));
        if (user.isExpired() || rejected.remove(user.getToken())) return;
        try {
            server.revoke(user.getToken());
        } catch (RuntimeException e) {
            // The token expires anyway
        }
    }
}
