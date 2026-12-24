package mandatum.server.controller;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

import mandatum.server.token.TokenAuthentication;
import mandatum.server.token.Tokens;

import lombok.RequiredArgsConstructor;

// Tokens for programs, which last longer than those of a session and have a name
@RestController
@RequestMapping("/auth/tokens")
@RequiredArgsConstructor
@Tag(name = "Tokens")
public class ApiTokenController {
    public record CreateRequest(String name, @Schema(description = "How long it lasts, up to 365") Integer days) {}
    public record ApiToken(String id, String name, Instant createdAt, Instant expiresAt) {}
    public record CreateResponse(String id, String name, Instant expiresAt, String token) {}

    private static final int MAX_DAYS = 365;

    private final Tokens tokens;

    @GetMapping
    @Operation(summary = "The API tokens of the user", description = "Not with one of them")
    public List<ApiToken> all(Authentication authentication) {
        return own(authentication).stream().sorted(Comparator.comparing(Tokens.Token::createdAt).reversed())
            .map(t -> new ApiToken(t.id(), t.name(), t.createdAt(), t.expiresAt())).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create an API token", description = "Its value is only in this answer. Not with another API token")
    public CreateResponse create(@RequestBody CreateRequest request, Authentication authentication) {
        checkNotApiToken(authentication);
        var name = Objects.requireNonNull(request.name(), "name").strip();
        int days = Objects.requireNonNull(request.days(), "days");
        if (name.isEmpty() || name.length() > 50) throw new IllegalArgumentException("The name must have 1 to 50 characters");
        if (days < 1 || days > MAX_DAYS) throw new IllegalArgumentException("The days must be from 1 to " + MAX_DAYS);
        var issued = tokens.issue(authentication.getName(), TokenController.roles(authentication), name, Duration.ofDays(days));
        return new CreateResponse(issued.token().id(), name, issued.token().expiresAt(), issued.value());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Revoke an API token", description = "Not with one of them")
    public void revoke(@PathVariable String id, Authentication authentication) {
        if (own(authentication).stream().noneMatch(t -> t.id().equals(id))) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such token");
        tokens.revoke(id);
    }

    private List<Tokens.Token> own(Authentication authentication) {
        checkNotApiToken(authentication);
        return tokens.of(authentication.getName()).stream().filter(t -> !t.isSession()).toList();
    }

    private static void checkNotApiToken(Authentication authentication) {
        if (authentication instanceof TokenAuthentication t && !t.token().isSession()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
}
