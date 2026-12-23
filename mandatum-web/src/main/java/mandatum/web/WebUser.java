package mandatum.web;

import java.io.Serializable;
import java.time.Instant;
import java.util.Set;

import org.springframework.security.core.AuthenticatedPrincipal;

import lombok.Getter;

// The logged-in user, with the mandatum-server token used to act on their behalf. Serialized with the
// web session in the database, token included, so sessions survive a restart.
@Getter
public class WebUser implements AuthenticatedPrincipal, Serializable {
    private static final long serialVersionUID = 1;

    private final String name;
    private final String token;
    private final Instant tokenExpiresAt;
    private final Set<String> roles;

    public WebUser(String name, String token, Instant tokenExpiresAt, Set<String> roles) {
        this.name = name;
        this.token = token;
        this.tokenExpiresAt = tokenExpiresAt;
        this.roles = Set.copyOf(roles);
    }

    public boolean isAdmin() {
        return roles.contains("ADMIN");
    }

    public boolean isTrader() {
        return roles.contains("TRADER");
    }

    public boolean isExpired() {
        return !tokenExpiresAt.isAfter(Instant.now());
    }

    @Override
    public String toString() {
        return name;
    }
}
