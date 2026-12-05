package com.dsuttz.ocmanager;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        String adminKeyHash,
        String jwtSecret,
        String secretEncKey,
        int tokenHours,
        String tornBase) {
}
