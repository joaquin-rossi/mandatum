package mandatum.web;

import java.io.IOException;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.RequestCache;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import mandatum.web.controller.LoginController;

@Configuration
public class SecurityConfig {
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ServerAuthenticationProvider provider, WebSessions webSessions,
                                            RequestCache requestCache) throws Exception {
        var successHandler = new SavedRequestAwareAuthenticationSuccessHandler() {
            @Override
            public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws ServletException, IOException {
                // The page may be one of a trader, who signed in here before
                if (!((WebUser) authentication.getPrincipal()).isTrader()) requestCache.removeRequest(request, response);
                super.onAuthenticationSuccess(request, response, authentication);
            }
        };
        successHandler.setRequestCache(requestCache);
        return http
            .authenticationProvider(provider)
            .authorizeHttpRequests(auth -> auth
                // Ending a /live stream dispatches again
                .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                .requestMatchers("/login", "/live", "/css/**", "/js/**", "/img/**", "/error").permitAll()
                .requestMatchers("/admin/**").hasRole("ADMIN")
                .requestMatchers("/trading/**").hasRole("TRADER")
                .anyRequest().authenticated())
            .requestCache(cache -> cache.requestCache(requestCache))
            .formLogin(form -> form
                .loginPage("/login")
                .successHandler(successHandler)
                .failureHandler(SecurityConfig::loginFailed)
                .permitAll())
            .logout(logout -> logout.addLogoutHandler(webSessions).logoutSuccessUrl("/login?logout"))
            .build();
    }

    // The page that needed signing in, to go back to it afterwards
    @Bean
    RequestCache requestCache() {
        var cache = new HttpSessionRequestCache();
        cache.setMatchingRequestParameterName(null);
        cache.setRequestMatcher(r -> r.getMethod().equals("GET") && r.getServletPath().matches("/|/(market|trading)(/.*)?"));
        return cache;
    }

    // The session is stored in the database, so keep only the message: the exception may carry the password
    private static void loginFailed(HttpServletRequest request, HttpServletResponse response, AuthenticationException e) throws IOException {
        request.getSession().setAttribute(LoginController.ERROR, e.getMessage());
        response.sendRedirect(request.getContextPath() + "/login?error");
    }
}
