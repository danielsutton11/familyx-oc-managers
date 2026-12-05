package com.dsuttz.ocmanager.security;

import com.dsuttz.ocmanager.AppProperties;
import com.dsuttz.ocmanager.api.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/** Admin endpoints: X-Admin-Key whose SHA-256 matches ADMIN_KEY_HASH, compared in constant time. */
@Component
public class AdminInterceptor implements HandlerInterceptor {
    private final byte[] expectedHash;

    public AdminInterceptor(AppProperties props) {
        String hex = props.adminKeyHash() == null ? "" : props.adminKeyHash().trim().toLowerCase(Locale.ROOT);
        this.expectedHash = hex.length() == 64 ? HexFormat.of().parseHex(hex) : null;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (expectedHash == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "admin_disabled", "ADMIN_KEY_HASH is not set");
        }
        String key = req.getHeader("X-Admin-Key");
        if (key == null || !MessageDigest.isEqual(expectedHash, sha256(key))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized", "Bad admin key");
        }
        return true;
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
