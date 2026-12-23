package mandatum.web;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

// Accounts the login offers to sign in with one click; none if not configured
@ConfigurationProperties("mandatum")
public record DemoAccounts(List<Account> demoAccounts) {
    public record Account(String name, String password, String role) {}
}
