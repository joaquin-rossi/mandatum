package mandatum.web.client;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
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

    public record Account(String name, List<String> roles, boolean disabled) {}

    public record Day(LocalDate day, long bytes) {}

    public record Status(double ordersPerSecond, int streams, int webSockets, long stateBytes, long freeBytes, List<Day> days) {}

    public record AdminAction(long id, Instant time, String admin, String type, String target, String detail) {}

    // Of 30 seconds. median and p99: how long the orders took to be recorded, null if there were none
    public record LoadInterval(Instant start, double ordersPerSecond, Double medianMillis, Double p99Millis) {}

    // What a user has in a symbol
    public record Participant(String participant, long orders, long openBuy, long openSell, long position) {}

    public record ParticipantOrder(String participant, OrderInfo order) {}

    public record TradeReport(long tradeId, Instant time, String symbol, TradeInfo.Fill fill, String takerSide, String buyer, long buyOrderId, String seller, long sellOrderId) {
        public TradeInfo trade() {
            return new TradeInfo(tradeId, symbol, fill, takerSide, time, List.of());
        }
    }

    public record ApiToken(String id, String name, Instant createdAt, Instant expiresAt) {}

    public record NewApiToken(String id, String name, Instant expiresAt, String token) {}

    // Whose orders, and the token to ask for them: the trader's or that of an admin. path: where they are
    public record Trader(String token, String path) {
        public static Trader own(String token) {
            return new Trader(token, "");
        }

        public static Trader of(String adminToken, String name) {
            return new Trader(adminToken, "/admin/users/" + encode(name));
        }
    }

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

    public static final int MAX_OWN_TRADES = 1000;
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
        delete(token, "/auth/token");
    }

    public void createSymbol(String token, String symbol, int decimals, String currency, String sign) {
        send(HttpRequest.newBuilder(properties.resolve("/admin/symbols/" + symbol + "?decimals=" + decimals
                + "&currency=" + encode(currency) + "&sign=" + encode(sign)))
            .header("Authorization", bearer(token))
            .POST(HttpRequest.BodyPublishers.noBody()));
    }

    public void setPaused(String token, boolean paused) {
        send(json(token, "/admin/exchange", "PATCH", mapper.createObjectNode().put("paused", paused)));
    }

    public void setPaused(String token, String symbol, boolean paused) {
        send(json(token, "/admin/symbols/" + symbol, "PATCH", mapper.createObjectNode().put("paused", paused)));
    }

    public void announce(String token, String text) {
        send(json(token, "/admin/announcement", "PUT", mapper.createObjectNode().put("text", text)));
    }

    public void removeAnnouncement(String token) {
        delete(token, "/admin/announcement");
    }

    public List<Participant> participants(String token, String symbol) {
        return List.of(mapper.readValue(get(token, "/admin/symbols/" + symbol + "/participants").orElseThrow(), Participant[].class));
    }

    // The orders of every user in a symbol. Returns how many
    public int clear(String token, String symbol) {
        return mapper.readTree(delete(token, "/admin/symbols/" + symbol + "/orders")).get("orderIds").size();
    }

    public List<Account> accounts(String token) {
        return List.of(mapper.readValue(get(token, "/admin/users").orElseThrow(), Account[].class));
    }

    public void createAccount(String token, String name, String password, String role) {
        var body = mapper.createObjectNode().put("name", name).put("password", password);
        body.putArray("roles").add(role);
        send(json(token, "/admin/users", "POST", body));
    }

    public Optional<Account> account(String token, String name) {
        return get(token, "/admin/users/" + encode(name)).map(body -> mapper.readValue(body, Account.class));
    }

    public void setPassword(String token, String name, String password) {
        send(json(token, "/admin/users/" + encode(name), "PATCH", mapper.createObjectNode().put("password", password)));
    }

    public void setDisabled(String token, String name, boolean disabled) {
        send(json(token, "/admin/users/" + encode(name), "PATCH", mapper.createObjectNode().put("disabled", disabled)));
    }

    public Status status(String token) {
        return mapper.readValue(get(token, "/admin/status").orElseThrow(), Status.class);
    }

    public List<LoadInterval> load(String token) {
        return List.of(mapper.readValue(get(token, "/admin/load").orElseThrow(), LoadInterval[].class));
    }

    public Optional<ParticipantOrder> anyOrder(String token, long orderId) {
        return get(token, "/admin/orders/" + orderId).map(mapper::readTree)
            .map(o -> new ParticipantOrder(o.get("participant").asString(), OrderInfo.of(o.get("order"))));
    }

    public Optional<TradeReport> anyTrade(String token, long tradeId) {
        return get(token, "/admin/trades/" + tradeId).map(body -> mapper.readValue(body, TradeReport.class));
    }

    // before: null for the newest
    public List<AdminAction> adminActions(String token, Long before, int limit) {
        return List.of(mapper.readValue(get(token, "/admin/actions?limit=" + limit + (before == null ? "" : "&before=" + before)).orElseThrow(), AdminAction[].class));
    }

    // The trades of a day as CSV, to be closed
    public InputStream trades(String token, LocalDate day) {
        return download(token, "/admin/trades?day=" + day);
    }

    // The same, only the user's
    public InputStream ownTrades(String token, LocalDate day) {
        return download(token, "/trades.csv?day=" + day);
    }

    private InputStream download(String token, String path) {
        var response = exchange(HttpRequest.newBuilder(properties.resolve(path)).header("Authorization", bearer(token)),
            HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() == 200) return response.body();
        try (var body = response.body()) {
            check(response.statusCode(), new String(body.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new RequestFailedException("Exchange service unavailable");
        }
        throw new RequestFailedException("Unexpected answer: " + response.statusCode());
    }

    public void changePassword(String token, String current, String password) {
        send(json(token, "/auth/password", "PUT", mapper.createObjectNode().put("current", current).put("password", password)));
    }

    public List<ApiToken> apiTokens(String token) {
        return List.of(mapper.readValue(get(token, "/auth/tokens").orElseThrow(), ApiToken[].class));
    }

    public NewApiToken createApiToken(String token, String name, int days) {
        return mapper.readValue(send(json(token, "/auth/tokens", "POST", mapper.createObjectNode().put("name", name).put("days", days))).body(), NewApiToken.class);
    }

    public void revokeApiToken(String token, String id) {
        delete(token, "/auth/tokens/" + encode(id));
    }

    public SubmitResponse submit(String token, NewOrder order) {
        return mapper.readValue(send(json(token, "/orders", "POST", mapper.valueToTree(order))).body(), SubmitResponse.class);
    }

    public void cancel(Trader trader, long orderId) {
        delete(trader.token(), trader.path() + "/orders/" + orderId);
    }

    // symbol: null for every one. Returns how many
    public int cancelAll(Trader trader, String symbol) {
        return mapper.readTree(delete(trader.token(), trader.path() + "/orders" + (symbol == null ? "" : "?symbol=" + encode(symbol)))).get("orderIds").size();
    }

    // qty: what it is left with. Null for what does not change
    public SubmitResponse change(String token, long orderId, Long qty, Long price) {
        var body = mapper.createObjectNode().put("qty", qty).put("price", price);
        return mapper.readValue(send(json(token, "/orders/" + orderId, "PATCH", body)).body(), SubmitResponse.class);
    }

    private String delete(String token, String path) {
        return send(HttpRequest.newBuilder(properties.resolve(path)).header("Authorization", bearer(token)).DELETE()).body();
    }

    private HttpRequest.Builder json(String token, String path, String method, JsonNode body) {
        return HttpRequest.newBuilder(properties.resolve(path))
            .header("Authorization", bearer(token))
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
    }

    public List<OpenOrder> openOrders(Trader trader) {
        var orders = new ArrayList<OpenOrder>();
        for (var o : mapper.readTree(get(trader.token(), trader.path() + "/orders").orElseThrow())) {
            var order = o.get("order");
            orders.add(new OpenOrder(o.get("symbol").asString(), o.get("orderId").asLong(), order.get("side").asString(),
                order.get("price").isNull() ? null : order.get("price").asLong(), order.get("qty").asLong(), !order.get("trigger").isNull()));
        }
        return orders;
    }

    public List<Position> positions(Trader trader) {
        return List.of(mapper.readValue(get(trader.token(), trader.path() + "/positions").orElseThrow(), Position[].class));
    }

    public Optional<OrderInfo> order(String token, long orderId) {
        return get(token, "/orders/" + orderId).map(body -> OrderInfo.of(mapper.readTree(body)));
    }

    public Optional<TradeInfo> trade(String token, long tradeId) {
        return get(token, "/trades/" + tradeId).map(body -> mapper.readValue(body, TradeInfo.class));
    }

    // The user's in a symbol, newest first and up to MAX_OWN_TRADES
    public List<OwnTrade> ownTrades(String token, String symbol, Instant from) {
        return List.of(mapper.readValue(get(token, "/trades?symbol=" + encode(symbol) + "&from=" + from + "&limit=" + MAX_OWN_TRADES).orElseThrow(), OwnTrade[].class));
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

    // symbol: null for every one; types: of the events, empty for all of them; before: where the page starts, null for the newest events. Many of them may be few lines, so they are
    // read until the page is full; not all, or the trades of a huge order would take too long.
    public Activity activity(Trader trader, String symbol, List<String> types, Long before, int maxLines) {
        var lines = new EventLines(maxLines);
        var filter = (symbol == null ? "" : "&symbol=" + encode(symbol)) + (types.isEmpty() ? "" : "&types=" + String.join(",", types));
        for (int i = 0; i < MAX_ACTIVITY_READS; i++) {
            var changes = mapper.readTree(get(trader.token(), trader.path() + "/activity?limit=" + ACTIVITY_READ + filter + (before == null ? "" : "&before=" + before)).orElseThrow());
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

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String basicAuth(String user, String password) {
        var credentials = (user + ":" + password).getBytes(StandardCharsets.UTF_8);
        return "Basic " + Base64.getEncoder().encodeToString(credentials);
    }

    private HttpResponse<String> send(HttpRequest.Builder request) {
        var response = exchange(request, HttpResponse.BodyHandlers.ofString());
        check(response.statusCode(), response.body());
        return response;
    }

    private <T> HttpResponse<T> exchange(HttpRequest.Builder request, HttpResponse.BodyHandler<T> handler) {
        try {
            return client.send(request.timeout(TIMEOUT).build(), handler);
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
    }

    private void check(int status, String body) {
        if (status == 401) throw new UnauthorizedException();
        if (status == 403) throw new RequestFailedException("Not allowed");
        if (status == 404) throw new NotFoundException(detail(body));
        if (status >= 400) throw new RequestFailedException(detail(body));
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
