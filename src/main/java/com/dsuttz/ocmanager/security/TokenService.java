package com.dsuttz.ocmanager.security;

import com.dsuttz.ocmanager.AppProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** Minimal HS256 JWT: header.payload.signature, holding player, name, faction and expiry. */
@Service
public class TokenService {
    private static final Base64.Encoder ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DEC = Base64.getUrlDecoder();
    private static final String HEADER = ENC.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));

    private final byte[] secret;
    private final int hours;
    private final ObjectMapper json;

    public TokenService(AppProperties props, ObjectMapper json) {
        if (props.jwtSecret() == null || props.jwtSecret().length() < 32) {
            throw new IllegalStateException("JWT_SECRET must be set to at least 32 characters");
        }
        this.secret = props.jwtSecret().getBytes(StandardCharsets.UTF_8);
        this.hours = props.tokenHours() > 0 ? props.tokenHours() : 12;
        this.json = json;
    }

    public record Issued(String token, Instant expiresAt) {}

    public Issued issue(Member m) {
        Instant exp = Instant.now().plusSeconds(hours * 3600L);
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", m.playerId());
        claims.put("name", m.name());
        claims.put("fid", m.factionId());
        claims.put("exp", exp.getEpochSecond());
        try {
            String payload = ENC.encodeToString(json.writeValueAsBytes(claims));
            String body = HEADER + "." + payload;
            return new Issued(body + "." + sign(body), exp);
        } catch (Exception e) {
            throw new IllegalStateException("Could not issue token", e);
        }
    }

    /** Returns the member, or null if the token is malformed, forged or expired. */
    public Member verify(String token) {
        if (token == null) return null;
        String[] parts = token.split("\\.");
        if (parts.length != 3 || !parts[0].equals(HEADER)) return null;
        String expected = sign(parts[0] + "." + parts[1]);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), parts[2].getBytes(StandardCharsets.US_ASCII))) {
            return null;
        }
        try {
            JsonNode c = json.readTree(DEC.decode(parts[1]));
            if (c.path("exp").asLong(0) < Instant.now().getEpochSecond()) return null;
            return new Member(c.path("sub").asLong(), c.path("name").asText(""), c.path("fid").asLong());
        } catch (Exception e) {
            return null;
        }
    }

    private String sign(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return ENC.encodeToString(mac.doFinal(data.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
