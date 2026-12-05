package com.dsuttz.ocmanager.api;

import com.dsuttz.ocmanager.security.Member;
import com.dsuttz.ocmanager.security.RateLimiter;
import com.dsuttz.ocmanager.security.TokenService;
import com.dsuttz.ocmanager.service.EditorService;
import com.dsuttz.ocmanager.torn.TornClient;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class AuthController {
    private final TornClient torn;
    private final TokenService tokens;
    private final EditorService editors;
    private final RateLimiter limiter;
    private final JdbcTemplate db;

    public AuthController(TornClient torn, TokenService tokens, EditorService editors, RateLimiter limiter, JdbcTemplate db) {
        this.torn = torn;
        this.tokens = tokens;
        this.editors = editors;
        this.limiter = limiter;
        this.db = db;
    }

    public record SessionRequest(String apiKey) {}

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }

    /** Checks the Torn key once and swaps it for a short-lived token. The key is never stored. */
    @PostMapping("/auth/session")
    public Map<String, Object> session(@RequestBody SessionRequest body, HttpServletRequest req) {
        if (!limiter.allow(req.getRemoteAddr())) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate_limited", "Too many sign-ins, try again in a minute");
        }
        String key = body == null || body.apiKey() == null ? "" : body.apiKey().trim();
        if (!key.matches("[A-Za-z0-9]{16}")) throw ApiException.badRequest("That doesn't look like a Torn API key");

        TornClient.Profile p;
        try {
            p = torn.profile(key);
        } catch (TornClient.TornException e) {
            if (e.isBadKey()) throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid_key", "Torn rejected that API key");
            throw new ApiException(HttpStatus.BAD_GATEWAY, "torn_unavailable", "Couldn't reach the Torn API, try again shortly");
        }

        List<Boolean> active = p.factionId() == 0 ? List.of()
                : db.queryForList("SELECT active FROM faction WHERE faction_id = ?", Boolean.class, p.factionId());
        Map<String, Object> out = new LinkedHashMap<>();
        if (active.isEmpty() || !active.get(0)) {
            out.put("enabled", false);
            return out;
        }
        Member m = new Member(p.playerId(), p.name(), p.factionId());
        TokenService.Issued t = tokens.issue(m);
        out.put("enabled", true);
        out.put("token", t.token());
        out.put("expiresAt", t.expiresAt().toString());
        out.put("playerId", m.playerId());
        out.put("factionId", m.factionId());
        out.put("isEditor", editors.isEditor(m.factionId(), m.playerId()));
        return out;
    }
}
