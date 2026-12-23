package mandatum.web;

import java.io.IOException;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.SecurityFilterChain;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import mandatum.web.controller.LoginController;

@Configuration
public class SecurityConfig {
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ServerAuthenticationProvider provider, WebSessions webSessions) throws Exception {
        return http
            .authenticationProvider(provider)
            .authorizeHttpRequests(auth -> auth
                // Ending a /live stream dispatches again
                .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                .requestMatchers("/login", "/css/**", "/js/**", "/error").permitAll()
                .requestMatchers("/admin/**").hasRole("ADMIN")
                .requestMatchers("/trading/**").hasRole("TRADER")
                .anyRequest().authenticated())
            .formLogin(form -> form
                .loginPage("/login")
                .defaultSuccessUrl("/", true)
                .failureHandler(SecurityConfig::loginFailed)
                .permitAll())
            .logout(logout -> logout.addLogoutHandler(webSessions).logoutSuccessUrl("/login?logout"))
            .build();
    }

    // The session is stored in the database, so keep only the message: the exception may carry the password
    private static void loginFailed(HttpServletRequest request, HttpServletResponse response, AuthenticationException e) throws IOException {
        request.getSession().setAttribute(LoginController.ERROR, e.getMessage());
        response.sendRedirect(request.getContextPath() + "/login?error");
    }
}
