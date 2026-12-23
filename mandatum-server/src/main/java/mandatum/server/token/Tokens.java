package mandatum.server.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import mandatum.server.MandatumProperties;

import lombok.RequiredArgsConstructor;

// Opaque access tokens: a token is valid while it is here
@Component
@RequiredArgsConstructor
public class Tokens {
    // id: the hash of the token's value, which only its owner knows
    public record Token(String id, String user, List<String> roles, Instant expiresAt) {}
    public record Issued(String value, Token token) {}

    private static final int TOKEN_BYTES = 32;

    private final MandatumProperties properties;
    private final TokenStore store;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Token> tokens = new ConcurrentHashMap<>();
    private final Map<String, List<Runnable>> onEnd = new ConcurrentHashMap<>();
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
        var bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        var value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var token = new Token(hash(value), user, List.copyOf(roles), Instant.now().plus(properties.tokenTtl()));
        add(token);
        store.insert(token);
        return new Issued(value, token);
    }

    private void add(Token token) {
        tokens.put(token.id(), token);
        var ttl = Duration.between(Instant.now(), token.expiresAt());
        expirer.schedule(() -> revoke(token.id()), ttl.toMillis(), TimeUnit.MILLISECONDS);
    }

    public Optional<Token> find(String value) {
        var token = tokens.get(hash(value));
        if (token == null || token.expiresAt().isBefore(Instant.now())) return Optional.empty();
        return Optional.of(token);
    }

    public void revoke(String id) {
        if (tokens.remove(id) != null) store.delete(id);
        var callbacks = onEnd.remove(id);
        if (callbacks != null) callbacks.forEach(Runnable::run);
    }

    // Runs the callback when the token is revoked or expires (immediately if it already ended), unless
    // the returned action is run before
    public Runnable onEnd(String id, Runnable callback) {
        // Atomic with the removal in revoke(), so no callback is added to a list that already ran
        onEnd.compute(id, (i, callbacks) -> {
            if (callbacks == null) callbacks = new CopyOnWriteArrayList<>();
            callbacks.add(callback);
            return callbacks;
        });
        if (!tokens.containsKey(id)) revoke(id);
        return () -> onEnd.computeIfPresent(id, (i, callbacks) -> {
            callbacks.remove(callback);
            return callbacks.isEmpty() ? null : callbacks;
        });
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
