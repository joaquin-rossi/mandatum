package mandatum.web.client;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import mandatum.web.WebProperties;

import lombok.RequiredArgsConstructor;

// Request/response calls to mandatum-server
@Component
@RequiredArgsConstructor
public class MandatumClient {
    public record TokenResponse(String token, Instant expiresAt, String name, List<String> roles) {}

    public static class UnauthorizedException extends RuntimeException {}

    private static class NotFoundException extends RequestFailedException {
        NotFoundException() {
            super("Not found");
        }
    }

    public static class RequestFailedException extends RuntimeException {
        public RequestFailedException(String message) {
            super(message);
        }
    }

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final WebProperties properties;
    private final JsonMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    public TokenResponse token(String user, String password) {
        var response = send(HttpRequest.newBuilder(properties.resolve("/auth/token"))
            .header("Authorization", basicAuth(user, password))
            .POST(HttpRequest.BodyPublishers.noBody()));
        return mapper.readValue(response.body(), TokenResponse.class);
    }

    public void revoke(String token) {
        send(HttpRequest.newBuilder(properties.resolve("/auth/token"))
            .header("Authorization", bearer(token))
            .DELETE());
    }

    public void createSymbol(String token, String symbol) {
        send(HttpRequest.newBuilder(properties.resolve("/admin/symbols/" + symbol))
            .header("Authorization", bearer(token))
            .POST(HttpRequest.BodyPublishers.noBody()));
    }

    public Optional<OrderInfo> order(String token, long orderId) {
        return get(token, "/orders/" + orderId).map(body -> OrderInfo.of(mapper.readTree(body)));
    }

    public Optional<TradeInfo> trade(String token, long tradeId) {
        return get(token, "/trades/" + tradeId).map(body -> mapper.readValue(body, TradeInfo.class));
    }

    // Newest first
    public List<TradeInfo> trades(String token, String symbol, int limit) {
        return get(token, "/symbols/" + symbol + "/trades?limit=" + limit)
            .map(body -> List.of(mapper.readValue(body, TradeInfo[].class)))
            .orElse(List.of());
    }

    // The user's own events, newest first
    public List<TraderEventLine> activity(String token) {
        var lines = new ArrayList<TraderEventLine>();
        for (var change : mapper.readTree(get(token, "/activity").orElseThrow())) {
            lines.add(TraderEventLine.of(change));
        }
        return lines;
    }

    private Optional<String> get(String token, String path) {
        try {
            return Optional.of(send(HttpRequest.newBuilder(properties.resolve(path)).header("Authorization", bearer(token)).GET()).body());
        } catch (NotFoundException e) {
            return Optional.empty();
        }
    }

    public static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String basicAuth(String user, String password) {
        var credentials = (user + ":" + password).getBytes(StandardCharsets.UTF_8);
        return "Basic " + Base64.getEncoder().encodeToString(credentials);
    }

    private HttpResponse<String> send(HttpRequest.Builder request) {
        HttpResponse<String> response;
        try {
            response = client.send(request.timeout(TIMEOUT).build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new RequestFailedException("Exchange service unavailable");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RequestFailedException("Interrupted");
        }

        if (response.statusCode() == 401) throw new UnauthorizedException();
        if (response.statusCode() == 403) throw new RequestFailedException("Not allowed");
        if (response.statusCode() == 404) throw new NotFoundException();
        if (response.statusCode() >= 400) throw new RequestFailedException(detail(response.body()));
        return response;
    }

    private String detail(String body) {
        try {
            var detail = mapper.readTree(body).get("detail");
            return detail != null ? detail.asString() : body;
        } catch (RuntimeException e) {
            return body;
        }
    }
}
