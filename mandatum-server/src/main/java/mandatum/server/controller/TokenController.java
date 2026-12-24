package mandatum.server.controller;

import java.time.Instant;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import mandatum.server.token.TokenAuthentication;
import mandatum.server.token.Tokens;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/auth/token")
@RequiredArgsConstructor
@Tag(name = "Tokens")
public class TokenController {
    public record TokenResponse(String token, Instant expiresAt, String name, List<String> roles) {}

    private final Tokens tokens;

    @PostMapping
    @Operation(summary = "Get a token", description = "For a session. Requires username and password: a token cannot be used to get another one")
    public ResponseEntity<TokenResponse> issue(Authentication authentication) {
        if (authentication instanceof TokenAuthentication) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        var issued = tokens.issue(authentication.getName(), roles(authentication));
        var token = issued.token();
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(new TokenResponse(issued.value(), token.expiresAt(), token.user(), token.roles()));
    }

    static List<String> roles(Authentication authentication) {
        return authentication.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .filter(a -> a.startsWith("ROLE_"))
            .map(a -> a.substring("ROLE_".length()))
            .toList();
    }

    @DeleteMapping
    @Operation(summary = "Revoke the token used in this request")
    public ResponseEntity<Void> revoke(Authentication authentication) {
        if (!(authentication instanceof TokenAuthentication t)) {
            return ResponseEntity.badRequest().build();
        }
        tokens.revoke(t.token().id());
        return ResponseEntity.noContent().build();
    }
}
