package mandatum.server.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Principal;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import mandatum.server.MandatumProperties;

import lombok.RequiredArgsConstructor;

// Opaque access tokens: a token is valid while it is here
@Component
@RequiredArgsConstructor
public class Tokens {
    // id: the hash of the token's value, which only its owner knows. name: given by its owner, null if it is of a session
    public record Token(String id, String user, List<String> roles, String name, Instant createdAt, Instant expiresAt) {
        public boolean isSession() {
            return name == null;
        }
    }
    public record Issued(String value, Token token) {}

    private static final int TOKEN_BYTES = 32;

    private final MandatumProperties properties;
    private final TokenStore store;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Token> tokens = new ConcurrentHashMap<>();
    private final Callbacks onEnd = new Callbacks();
    private final ScheduledExecutorService expirer = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "token-expirer");
        thread.setDaemon(true);
        return thread;
    });

    @PostConstruct
    void load() {
        for (var token : store.load()) {
            if (token.expiresAt().isAfter(Instant.now())) add(token);
        }
    }

    public Issued issue(String user, List<String> roles) {
        return issue(user, roles, null, properties.tokenTtl());
    }

    // name: null for a session
    public Issued issue(String user, List<String> roles, String name, Duration ttl) {
        var bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        var value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var now = Instant.now();
        var token = new Token(hash(value), user, List.copyOf(roles), name, now, now.plus(ttl));
        add(token);
        store.insert(token);
        return new Issued(value, token);
    }

    private void add(Token token) {
        tokens.put(token.id(), token);
        var ttl = Duration.between(Instant.now(), token.expiresAt());
        var unused = expirer.schedule(() -> revoke(token.id()), ttl.toMillis(), TimeUnit.MILLISECONDS);
    }

    public Optional<Token> find(String value) {
        var token = tokens.get(hash(value));
        if (token == null || token.expiresAt().isBefore(Instant.now())) return Optional.empty();
        return Optional.of(token);
    }

    public void revoke(String id) {
        if (tokens.remove(id) != null) store.delete(id);
        onEnd.run(id);
    }

    // The user's. Not the one that asks for it
    public void endSessions(String user, Principal asking) {
        var current = asking instanceof TokenAuthentication t ? t.token().id() : null;
        of(user).stream().filter(t -> t.isSession() && !t.id().equals(current)).forEach(t -> revoke(t.id()));
    }

    public List<Token> of(String user) {
        return tokens.values().stream().filter(t -> t.user().equals(user)).toList();
    }

    // Runs the callback when the token is revoked or expires (immediately if it already ended), unless
    // the returned action is run before
    public Runnable onEnd(String id, Runnable callback) {
        var takeBack = onEnd.add(id, callback);
        if (!tokens.containsKey(id)) revoke(id);
        return takeBack;
    }

    private static String hash(String value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @PreDestroy
    void stop() {
        expirer.shutdownNow();
    }
}
