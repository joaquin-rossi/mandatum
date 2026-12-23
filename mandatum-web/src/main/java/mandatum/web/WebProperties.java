package mandatum.web;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("mandatum.server")
public record WebProperties(URI url, String marketUser, String marketPassword) {
    public URI resolve(String path) {
        return url.resolve(path);
    }

    public URI resolveWebSocket(String path) {
        var http = resolve(path).toString();
        return URI.create(http.replaceFirst("^http", "ws"));
    }
}
