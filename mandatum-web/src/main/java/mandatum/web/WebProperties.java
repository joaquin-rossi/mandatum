package mandatum.web;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("mandatum.server")
public record WebProperties(URI url) {
    public URI resolve(String path) {
        return url.resolve(path);
    }
}
