package mandatum.web;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("mandatum.server")
// publicUrl: where the browsers find it
public record WebProperties(URI url, URI publicUrl) {
    public URI resolve(String path) {
        return url.resolve(path);
    }
}
