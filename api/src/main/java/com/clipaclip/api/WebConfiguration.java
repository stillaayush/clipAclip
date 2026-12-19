package com.clipaclip.api;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfiguration implements WebMvcConfigurer {
    private final AccessTokenService accessTokenService;

    public WebConfiguration(AccessTokenService accessTokenService) {
        this.accessTokenService = accessTokenService;
    }

    @Override
    public void addCorsMappings(@NonNull CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins("http://localhost:3000")
                .allowedMethods("GET", "POST", "PUT", "OPTIONS")
                .allowedHeaders(HttpHeaders.CONTENT_TYPE, "X-Access-Token")
                .maxAge(3600);
    }

    @Override
    public void addInterceptors(@NonNull InterceptorRegistry registry) {
        HandlerInterceptor accessTokenInterceptor = new HandlerInterceptor() {
            @Override
            public boolean preHandle(
                    @NonNull HttpServletRequest request,
                    @NonNull HttpServletResponse response,
                    @NonNull Object handler) throws IOException {
                if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
                    return true;
                }
                String token = request.getHeader("X-Access-Token");
                if (token == null && request.getCookies() != null) {
                    for (Cookie cookie : request.getCookies()) {
                        if ("clipaclip-token".equals(cookie.getName())) {
                            token = cookie.getValue();
                            break;
                        }
                    }
                }
                if (!accessTokenService.isValid(token)) {
                    response.setStatus(401);
                    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    response.getWriter().write("{\"error\":\"Unauthorized\"}");
                    return false;
                }
                return true;
            }
        };
        registry.addInterceptor(accessTokenInterceptor)
                .addPathPatterns("/api/jobs", "/api/jobs/**", "/api/uploads/**");
    }
}
