package mandatum.web.controller;

import java.io.IOException;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import mandatum.web.WebSessions;
import mandatum.web.WebUser;
import mandatum.web.client.MandatumClient;

import lombok.RequiredArgsConstructor;

@ControllerAdvice
@RequiredArgsConstructor
public class ErrorAdvice {
    private final WebSessions webSessions;
    private final RequestCache requestCache;

    // mandatum-server no longer knows the token (e.g. it was restarted): sign in again to get a new one
    @ExceptionHandler(MandatumClient.UnauthorizedException.class)
    String unauthorized(HttpServletRequest request, HttpServletResponse response, @AuthenticationPrincipal WebUser user) {
        webSessions.end(request, user);
        requestCache.saveRequest(request, response);
        return "redirect:/login?expired";
    }

    @ExceptionHandler(MandatumClient.RequestFailedException.class)
    void unavailable(HttpServletResponse response) throws IOException {
        response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
    }
}
