package com.dsuttz.ocmanager.torn;

import com.dsuttz.ocmanager.AppProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Calls to the Torn API. Keys are passed in per call and never logged. */
@Component
public class TornClient {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper json;
    private final String base;

    public TornClient(AppProperties props, ObjectMapper json) {
        this.json = json;
        this.base = props.tornBase() == null || props.tornBase().isBlank() ? "https://api.torn.com" : props.tornBase();
    }

    public static class TornException extends RuntimeException {
        private final int tornCode;
        public TornException(int tornCode, String message) {
            super(message);
            this.tornCode = tornCode;
        }
        public int tornCode() { return tornCode; }
        /** Torn error codes that mean the key itself is bad (incorrect, disabled, paused, inactive owner). */
        public boolean isBadKey() { return tornCode == 2 || tornCode == 10 || tornCode == 13 || tornCode == 18; }
        /** Torn error 6: the player ID doesn't exist. */
        public boolean isBadId() { return tornCode == 6; }
    }

    public record Profile(long playerId, String name, long factionId) {}

    /** v1 user profile: player id, name and faction. Needs any Public-level key. */
    public Profile profile(String apiKey) {
        JsonNode r = get(base + "/user/?selections=profile&comment=ocmanager&key=" + URLEncoder.encode(apiKey, StandardCharsets.UTF_8), null);
        long factionId = r.path("faction").path("faction_id").asLong(0);
        return new Profile(r.path("player_id").asLong(), r.path("name").asText(""), factionId);
    }

    /** v1 basic profile of any player: their current name. Torn error 6 = no such player. */
    public String playerName(String apiKey, long playerId) {
        JsonNode r = get(base + "/user/" + playerId + "?selections=basic&comment=ocmanager&key=" + URLEncoder.encode(apiKey, StandardCharsets.UTF_8), null);
        String name = r.path("name").asText("");
        return name.isBlank() ? null : name;
    }

    /** v2 organized crimes catalogue. */
    public JsonNode organizedCrimes(String apiKey) {
        return get(base + "/v2/torn/organizedcrimes", apiKey);
    }

    private JsonNode get(String url, String headerKey) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15)).GET()
                    .header("Accept", "application/json");
            if (headerKey != null) b.header("Authorization", "ApiKey " + headerKey);
            HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode node = json.readTree(res.body());
            if (node.has("error")) {
                JsonNode e = node.get("error");
                throw new TornException(e.path("code").asInt(-1), e.path("error").asText("Torn API error"));
            }
            if (res.statusCode() >= 400) throw new TornException(-1, "Torn API returned HTTP " + res.statusCode());
            return node;
        } catch (TornException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TornException(-1, "Torn API request interrupted");
        } catch (Exception e) {
            throw new TornException(-1, "Torn API unreachable: " + e.getClass().getSimpleName());
        }
    }
}
