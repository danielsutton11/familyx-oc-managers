package com.dsuttz.ocmanager.security;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {
    private final AuthInterceptor auth;
    private final AdminInterceptor admin;

    public WebConfig(AuthInterceptor auth, AdminInterceptor admin) {
        this.auth = auth;
        this.admin = admin;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(admin).addPathPatterns("/api/admin/**");
        registry.addInterceptor(auth).addPathPatterns("/api/**")
                .excludePathPatterns("/api/admin/**", "/api/auth/**", "/api/health");
    }
}
