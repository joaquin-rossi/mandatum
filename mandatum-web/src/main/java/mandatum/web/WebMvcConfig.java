package mandatum.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import lombok.RequiredArgsConstructor;

@Configuration
@RequiredArgsConstructor
public class WebMvcConfig implements WebMvcConfigurer {
    private final WebSessions webSessions;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(webSessions).excludePathPatterns("/login", "/css/**", "/js/**", "/img/**", "/error");
    }
}
