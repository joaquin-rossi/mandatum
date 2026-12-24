package mandatum.web.client;

import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import mandatum.web.WebProperties;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class MandatumClient {
    public record TokenResponse(String token, Instant expiresAt, String name, List<String> roles) {}

    public record SubmitResponse(long orderId, long filled, List<Long> selfTrades) {}

    public record Account(String name, List<String> roles) {}

    // next: where the following page starts, null if there is none
    public record Activity(List<TraderEventLine> lines, Long next) {}

    public static class UnauthorizedException extends RuntimeException {}

    private static class NotFoundException extends RequestFailedException {
        NotFoundException(String message) {
            super(message);
        }
    }

    public static class RequestFailedException extends RuntimeException {
        public RequestFailedException(String message) {
            super(message);
        }
    }

    private static final int MAX_EVENTS = 500, ACTIVITY_READ = 100, MAX_ACTIVITY_READS = 20;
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

    public void createSymbol(String token, String symbol, int decimals, String currency, String sign) {
        send(HttpRequest.newBuilder(properties.resolve("/admin/symbols/" + symbol + "?decimals=" + decimals
                + "&currency=" + URLEncoder.encode(currency, StandardCharsets.UTF_8) + "&sign=" + URLEncoder.encode(sign, StandardCharsets.UTF_8)))
            .header("Authorization", bearer(token))
            .POST(HttpRequest.BodyPublishers.noBody()));
    }

    public void setPaused(String token, String symbol, boolean paused) {
        send(json(token, "/admin/symbols/" + symbol, "PATCH", mapper.createObjectNode().put("paused", paused)));
    }

    public List<Account> accounts(String token) {
        return List.of(mapper.readValue(get(token, "/admin/users").orElseThrow(), Account[].class));
    }

    public void createAccount(String token, String name, String password, String role) {
        var body = mapper.createObjectNode().put("name", name).put("password", password);
        body.putArray("roles").add(role);
        send(json(token, "/admin/users", "POST", body));
    }

    public SubmitResponse submit(String token, NewOrder order) {
        return mapper.readValue(send(json(token, "/orders", "POST", mapper.valueToTree(order))).body(), SubmitResponse.class);
    }

    public void cancel(String token, long orderId) {
        send(HttpRequest.newBuilder(properties.resolve("/orders/" + orderId))
            .header("Authorization", bearer(token))
            .DELETE());
    }

    // symbol: null for every one. Returns how many
    public int cancelAll(String token, String symbol) {
        var response = send(HttpRequest.newBuilder(properties.resolve("/orders" + (symbol == null ? "" : "?symbol=" + symbol)))
            .header("Authorization", bearer(token))
            .DELETE());
        return mapper.readTree(response.body()).get("orderIds").size();
    }

    // qty: what it is left with. Null for what does not change
    public SubmitResponse change(String token, long orderId, Long qty, Long price) {
        var body = mapper.createObjectNode().put("qty", qty).put("price", price);
        return mapper.readValue(send(json(token, "/orders/" + orderId, "PATCH", body)).body(), SubmitResponse.class);
    }

    private HttpRequest.Builder json(String token, String path, String method, JsonNode body) {
        return HttpRequest.newBuilder(properties.resolve(path))
            .header("Authorization", bearer(token))
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
    }

    public List<OpenOrder> openOrders(String token) {
        var orders = new ArrayList<OpenOrder>();
        for (var o : mapper.readTree(get(token, "/orders").orElseThrow())) {
            var order = o.get("order");
            orders.add(new OpenOrder(o.get("symbol").asString(), o.get("orderId").asLong(), order.get("side").asString(),
                order.get("price").isNull() ? null : order.get("price").asLong(), order.get("qty").asLong(), !order.get("trigger").isNull()));
        }
        return orders;
    }

    public List<Position> positions(String token) {
        return List.of(mapper.readValue(get(token, "/positions").orElseThrow(), Position[].class));
    }

    public Optional<OrderInfo> order(String token, long orderId) {
        return get(token, "/orders/" + orderId).map(body -> OrderInfo.of(mapper.readTree(body)));
    }

    public Optional<TradeInfo> trade(String token, long tradeId) {
        return get(token, "/trades/" + tradeId).map(body -> mapper.readValue(body, TradeInfo.class));
    }

    public List<TradeInfo> trades(String symbol, int limit) {
        return get(null, "/symbols/" + symbol + "/trades?limit=" + limit)
            .map(body -> List.of(mapper.readValue(body, TradeInfo[].class)))
            .orElse(List.of());
    }

    public List<Candle> candles(String symbol, ChartRange range, Instant from) {
        return get(null, "/symbols/" + symbol + "/candles?seconds=" + range.getInterval().toSeconds() + "&from=" + from)
            .map(body -> List.of(mapper.readValue(body, Candle[].class)))
            .orElse(List.of());
    }

    // before: where the page starts, null for the newest events. Many of them may be few lines, so they are
    // read until the page is full; not all, or the trades of a huge order would take too long.
    public Activity activity(String token, Long before, int maxLines) {
        var lines = new EventLines(maxLines);
        for (int i = 0; i < MAX_ACTIVITY_READS; i++) {
            var changes = mapper.readTree(get(token, "/activity?limit=" + ACTIVITY_READ + (before == null ? "" : "&before=" + before)).orElseThrow());
            for (var change : changes) {
                if (!lines.add(change)) return new Activity(lines.lines(), before);
                before = change.get("id").asLong();
            }
            if (changes.size() < ACTIVITY_READ) return new Activity(lines.lines(), null);
        }
        return new Activity(lines.lines(), before);
    }

    // The first ones after that id, oldest first and with the same fields as in the stream
    public List<JsonNode> eventsAfter(String token, long id) {
        var events = new ArrayList<JsonNode>();
        for (var change : mapper.readTree(get(token, "/activity?limit=" + MAX_EVENTS + "&after=" + id).orElseThrow())) {
            events.add(((ObjectNode) change.get("event")).put("id", change.get("id").asLong()).put("time", change.get("time").asString()));
        }
        return events;
    }

    // token: null for what is public
    private Optional<String> get(String token, String path) {
        try {
            var request = HttpRequest.newBuilder(properties.resolve(path));
            if (token != null) request.header("Authorization", bearer(token));
            return Optional.of(send(request).body());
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
        } catch (HttpConnectTimeoutException e) {
            throw new RequestFailedException("Exchange service unavailable");
        } catch (HttpTimeoutException e) {
            // It may have been done
            throw new RequestFailedException("No answer from the exchange: check the result before trying again");
        } catch (IOException e) {
            throw new RequestFailedException("Exchange service unavailable");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RequestFailedException("Interrupted");
        }

        if (response.statusCode() == 401) throw new UnauthorizedException();
        if (response.statusCode() == 403) throw new RequestFailedException("Not allowed");
        if (response.statusCode() == 404) throw new NotFoundException(detail(response.body()));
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
