package mandatum.web.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import mandatum.web.WebUser;

// Attributes every page uses
@ControllerAdvice
public class WebModel {
    @ModelAttribute("user")
    WebUser user(@AuthenticationPrincipal WebUser user) {
        return user;
    }
}
