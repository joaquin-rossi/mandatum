package mandatum.server.token;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

// A request authenticated with a bearer token
public class TokenAuthentication extends AbstractAuthenticationToken {
    private final Tokens.Token token;

    public TokenAuthentication(Tokens.Token token) {
        super(token.roles().stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList());
        this.token = token;
        setAuthenticated(true);
    }

    public Tokens.Token token() {
        return token;
    }

    @Override
    public Object getCredentials() {
        return null;
    }

    @Override
    public Object getPrincipal() {
        return token.user();
    }

    @Override
    public String getName() {
        return token.user();
    }
}
