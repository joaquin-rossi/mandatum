package mandatum.server;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.ExternalDocumentation;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

// Served in /v3/api-docs, and to read and try it in /swagger-ui.html
@Configuration
public class OpenApiConfig {
    @Bean
    OpenAPI openApi() {
        return new OpenAPI()
            .info(new Info().title("Mandatum").version("1").description("""
                Prices and quantities are whole numbers. The decimals of a symbol tell how many of the last digits of its prices go after the point, and its currency what they are in.
                Errors are problem details (RFC 9457).""")
                .license(new License().name("AGPL-3.0-or-later").url("https://www.gnu.org/licenses/agpl-3.0.html")))
            .externalDocs(new ExternalDocumentation().description("Source").url("https://github.com/joaquin-rossi/mandatum"))
            .components(new Components()
                .addSecuritySchemes("basic", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("basic").description("To get a token"))
                .addSecuritySchemes("token", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").description("From POST /auth/token")))
            .addSecurityItem(new SecurityRequirement().addList("token"))
            .addSecurityItem(new SecurityRequirement().addList("basic"));
    }
}
