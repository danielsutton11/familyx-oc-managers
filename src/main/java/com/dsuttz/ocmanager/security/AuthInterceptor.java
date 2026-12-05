package com.dsuttz.ocmanager.security;

import com.dsuttz.ocmanager.api.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;

/** Member endpoints: needs a valid Bearer token for a faction that is still set up and active. */
@Component
public class AuthInterceptor implements HandlerInterceptor {
    private final TokenService tokens;
    private final JdbcTemplate db;

    public AuthInterceptor(TokenService tokens, JdbcTemplate db) {
        this.tokens = tokens;
        this.db = db;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if ("OPTIONS".equals(req.getMethod())) return true;
        String header = req.getHeader("Authorization");
        String token = header != null && header.startsWith("Bearer ") ? header.substring(7).trim() : null;
        Member m = tokens.verify(token);
        if (m == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized", "Sign in again");
        }
        List<Boolean> active = db.queryForList("SELECT active FROM faction WHERE faction_id = ?", Boolean.class, m.factionId());
        if (active.isEmpty() || !active.get(0)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "faction_disabled", "Your faction is not set up on this service");
        }
        req.setAttribute(Member.ATTR, m);
        return true;
    }
}
