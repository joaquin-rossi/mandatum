package mandatum.web;

import java.util.HashSet;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import mandatum.web.client.MandatumClient;

import lombok.RequiredArgsConstructor;

// Exchanges the login's username and password for a mandatum-server token; the password is not kept
@Component
@RequiredArgsConstructor
public class ServerAuthenticationProvider implements AuthenticationProvider {
    private final MandatumClient server;

    @Override
    public Authentication authenticate(Authentication authentication) {
        MandatumClient.TokenResponse token;
        try {
            token = server.token(authentication.getName(), String.valueOf(authentication.getCredentials()));
        } catch (MandatumClient.UnauthorizedException e) {
            throw new BadCredentialsException("Invalid username or password");
        } catch (RuntimeException e) {
            throw new AuthenticationServiceException("Exchange service unavailable", e);
        }

        var user = new WebUser(token.name(), token.token(), token.expiresAt(), new HashSet<>(token.roles()));
        if (!user.isTrader() && !user.isAdmin()) {
            server.revoke(token.token());
            throw new DisabledException("This account cannot use the web");
        }

        var authorities = token.roles().stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList();
        return UsernamePasswordAuthenticationToken.authenticated(user, null, authorities);
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
