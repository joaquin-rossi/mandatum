package mandatum.server;

import jakarta.servlet.DispatcherType;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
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
                .requestMatchers("/admin/**").hasRole("ADMIN")
                .requestMatchers("/trader", "/trader/**").hasRole("TRADER")
                .requestMatchers(HttpMethod.GET).authenticated()
                .requestMatchers("/orders/**").hasRole("TRADER")
                .anyRequest().authenticated())
            // Username and password (needed to get a token) or a bearer token
            .httpBasic(Customizer.withDefaults())
            .addFilterBefore(new BearerTokenFilter(tokens), BasicAuthenticationFilter.class)
            .build();
    }

    // Passwords in application.yaml are plain text for now. To hash them, replace this
    // with e.g. BCryptPasswordEncoder and store the hashes in application.yaml.
    @Bean
    @SuppressWarnings("deprecation")
    PasswordEncoder passwordEncoder() {
        return NoOpPasswordEncoder.getInstance();
    }

    @Bean
    UserDetailsService userDetailsService(MandatumProperties properties) {
        var users = properties.users().stream()
            .map(u -> User.withUsername(u.name())
                .password(u.password())
                .roles(u.roles().toArray(String[]::new))
                .build())
            .toList();
        return new InMemoryUserDetailsManager(users);
    }
}
