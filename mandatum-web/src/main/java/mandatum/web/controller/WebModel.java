package mandatum.web.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import mandatum.web.WebUser;
import mandatum.web.client.MarketData;

import lombok.RequiredArgsConstructor;

@ControllerAdvice
@RequiredArgsConstructor
public class WebModel {
    private final MarketData market;

    @ModelAttribute("exchangePaused")
    boolean exchangePaused() {
        return market.paused();
    }

    @ModelAttribute("announcement")
    String announcement() {
        return market.announcement();
    }

    @ModelAttribute("user")
    WebUser user(@AuthenticationPrincipal WebUser user) {
        return user;
    }
}
