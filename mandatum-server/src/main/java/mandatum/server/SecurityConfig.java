package mandatum.server;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;

import mandatum.server.token.BearerTokenFilter;
import mandatum.server.token.Tokens;

@Configuration
public class SecurityConfig {
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, Tokens tokens) throws Exception {
        return http
            .csrf(csrf -> csrf.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                // Market data is public
                .requestMatchers(HttpMethod.GET, "/exchange/events", "/symbols/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                .requestMatchers("/actuator/health").permitAll()
                .requestMatchers("/admin/**", "/actuator/**").hasRole("ADMIN")
                .requestMatchers("/trader", "/trader/**").hasRole("TRADER")
                .requestMatchers(HttpMethod.GET).authenticated()
                .requestMatchers("/orders/**").hasRole("TRADER")
                .anyRequest().authenticated())
            // Username and password (needed to get a token) or a bearer token
            .httpBasic(Customizer.withDefaults())
            .addFilterBefore(new BearerTokenFilter(tokens), BasicAuthenticationFilter.class)
            .build();
    }

    // Slow on purpose: a client that makes many requests should get a token
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
