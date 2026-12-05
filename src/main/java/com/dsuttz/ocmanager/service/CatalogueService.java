package com.dsuttz.ocmanager.service;

import com.dsuttz.ocmanager.torn.TornClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/** Keeps oc_catalogue in step with Torn's v2 organizedcrimes list. */
@Service
public class CatalogueService {
    private static final Logger log = LoggerFactory.getLogger(CatalogueService.class);

    private final JdbcTemplate db;
    private final TornClient torn;
    private final SecretService secrets;
    private final ObjectMapper json;

    public CatalogueService(JdbcTemplate db, TornClient torn, SecretService secrets, ObjectMapper json) {
        this.db = db;
        this.torn = torn;
        this.secrets = secrets;
        this.json = json;
    }

    public record Slot(String id, String label, String name) {}
    public record Crime(String key, String name, int difficulty, String prerequisite, List<Slot> slots) {}

    /** Fetches from Torn and stores. Returns how many crimes Torn listed. */
    @Transactional
    public int refresh() {
        String key = secrets.get(SecretService.CATALOGUE_KEY);
        if (key == null) throw new IllegalStateException("No Torn catalogue key set: PUT /api/admin/service-key first");
        return store(torn.organizedCrimes(key));
    }

    @Transactional
    public int store(JsonNode response) {
        JsonNode crimes = response.path("organizedcrimes");
        if (!crimes.isArray() || crimes.isEmpty()) throw new IllegalStateException("Torn returned no organized crimes");
        Timestamp now = Timestamp.from(Instant.now());
        Set<String> seen = new HashSet<>();
        for (JsonNode c : crimes) {
            String name = c.path("name").asText();
            String key = Names.key(name);
            ArrayNode slots = json.createArrayNode();
            for (JsonNode s : c.path("slots")) {
                ObjectNode o = slots.addObject();
                o.put("id", s.path("position_info").path("id").asText());
                o.put("label", s.path("position_info").path("label").asText(s.path("name").asText()));
                o.put("name", s.path("name").asText());
            }
            String prereq = c.path("prerequisite").isNull() ? null : c.path("prerequisite").asText(null);
            db.update("""
                    INSERT INTO oc_catalogue (crime_key, name, difficulty, prerequisite, slots, present, fetched_at)
                    VALUES (?, ?, ?, ?, ?::jsonb, TRUE, ?)
                    ON CONFLICT (crime_key) DO UPDATE SET name = EXCLUDED.name, difficulty = EXCLUDED.difficulty,
                      prerequisite = EXCLUDED.prerequisite, slots = EXCLUDED.slots, present = TRUE, fetched_at = EXCLUDED.fetched_at
                    """, key, name, c.path("difficulty").asInt(), prereq, slots.toString(), now);
            seen.add(key);
        }
        // Crimes Torn no longer lists are hidden, not deleted, so faction settings survive an API gap.
        List<String> all = db.queryForList("SELECT crime_key FROM oc_catalogue", String.class);
        for (String k : all) {
            if (!seen.contains(k)) db.update("UPDATE oc_catalogue SET present = FALSE WHERE crime_key = ?", k);
        }
        log.info("Catalogue refreshed: {} crimes", seen.size());
        return seen.size();
    }

    @Scheduled(cron = "0 17 4 * * *", zone = "UTC")
    public void daily() {
        tryRefresh("daily");
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        Timestamp last = db.queryForObject("SELECT max(fetched_at) FROM oc_catalogue", Timestamp.class);
        if (last == null || last.toInstant().isBefore(Instant.now().minusSeconds(86_400))) tryRefresh("startup");
    }

    private void tryRefresh(String why) {
        try {
            refresh();
        } catch (Exception e) {
            log.warn("Catalogue refresh ({}) skipped: {}", why, e.getMessage());
        }
    }

    public List<Crime> list() {
        return db.query("SELECT crime_key, name, difficulty, prerequisite, slots::text FROM oc_catalogue WHERE present ORDER BY difficulty, name",
                (rs, i) -> new Crime(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4), parseSlots(rs.getString(5))));
    }

    public Optional<Crime> find(String crimeKey) {
        return list().stream().filter(c -> c.key().equals(crimeKey)).findFirst();
    }

    public Instant lastFetched() {
        Timestamp t = db.queryForObject("SELECT max(fetched_at) FROM oc_catalogue", Timestamp.class);
        return t == null ? null : t.toInstant();
    }

    private List<Slot> parseSlots(String text) {
        try {
            List<Slot> out = new ArrayList<>();
            for (JsonNode s : json.readTree(text)) out.add(new Slot(s.path("id").asText(), s.path("label").asText(), s.path("name").asText()));
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }
}
