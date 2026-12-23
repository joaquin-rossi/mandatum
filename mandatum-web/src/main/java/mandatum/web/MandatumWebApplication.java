package mandatum.web;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class MandatumWebApplication {
    public static void main(String[] args) {
        SpringApplication.run(MandatumWebApplication.class, args);
    }
}
