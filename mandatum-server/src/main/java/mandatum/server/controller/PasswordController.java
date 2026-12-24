package mandatum.server.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import mandatum.server.Users;
import mandatum.server.token.TokenAuthentication;
import mandatum.server.token.Tokens;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@Tag(name = "Tokens")
public class PasswordController {
    public record PasswordRequest(String current, String password) {}

    private final Users users;
    private final Tokens tokens;

    @PutMapping("/auth/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Change the user's own password", description = "Ends their other sessions. The API tokens stay. 422 if the current one is wrong. Not with an API token")
    public void change(@RequestBody PasswordRequest request, Authentication authentication) {
        if (authentication instanceof TokenAuthentication t && !t.token().isSession()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (!users.hasPassword(authentication.getName(), request.current())) {
            throw new ErrorResponseException(HttpStatus.UNPROCESSABLE_CONTENT, ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, "The current password is wrong"), null);
        }
        users.setPassword(authentication.getName(), request.password());
        tokens.endSessions(authentication.getName(), authentication);
    }
}
