package mandatum.web.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import jakarta.servlet.http.HttpServletRequest;

import mandatum.web.WebUser;

@Controller
public class LoginController {
    public static final String ERROR = "loginError";

    @GetMapping("/login")
    String login(@AuthenticationPrincipal WebUser user, @RequestParam(required = false) String error, HttpServletRequest request, Model model) {
        if (user != null) return "redirect:/";
        if (error != null) {
            var session = request.getSession(false);
            var message = session == null ? null : session.getAttribute(ERROR);
            model.addAttribute("loginError", message != null ? message : "Sign in failed");
        }
        return "login";
    }
}
