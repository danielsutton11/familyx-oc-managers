package com.dsuttz.ocmanager.service;

import com.dsuttz.ocmanager.api.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/** A faction's crime, role and rule settings. Every change bumps faction.config_version (the ETag). */
@Service
public class ConfigService {
    public static final Set<String> RULE_TYPES = Set.of(
            "PAUSED_FIRST", "PAUSING_WITHIN", "RECRUITING", "HIGHEST_DIFFICULTY_MET", "EVERYTHING_ELSE");

    private final JdbcTemplate db;
    private final CatalogueService catalogue;
    private final AuditService audit;
    private final ObjectMapper json;

    public ConfigService(JdbcTemplate db, CatalogueService catalogue, AuditService audit, ObjectMapper json) {
        this.db = db;
        this.catalogue = catalogue;
        this.audit = audit;
        this.json = json;
    }

    public record RoleSetting(Integer minCpr, boolean paid) {}
    public record CrimeSetting(boolean blocked, Map<String, RoleSetting> roles) {}
    public record Rule(String type, Map<String, Object> params) {}
    public record Actor(Long playerId, String name) {
        public static final Actor ADMIN = new Actor(null, null);
    }

    public int version(long factionId) {
        List<Integer> v = db.queryForList("SELECT config_version FROM faction WHERE faction_id = ?", Integer.class, factionId);
        if (v.isEmpty()) throw ApiException.notFound("Faction " + factionId + " is not set up");
        return v.get(0);
    }

    public Map<String, Object> read(long factionId) {
        Map<String, Object> f = db.queryForMap("SELECT faction_id, name, config_version, updated_at FROM faction WHERE faction_id = ?", factionId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("factionId", factionId);
        out.put("name", f.get("name"));
        out.put("version", f.get("config_version"));
        out.put("updatedAt", ((java.sql.Timestamp) f.get("updated_at")).toInstant().toString());
        out.put("crimes", crimes(factionId));
        out.put("rules", rules(factionId));
        return out;
    }

    public Map<String, CrimeSetting> crimes(long factionId) {
        Map<String, CrimeSetting> out = new TreeMap<>();
        Map<String, Boolean> blocked = new HashMap<>();
        db.query("SELECT crime_key, blocked FROM oc_crime_config WHERE faction_id = ?",
                rs -> { blocked.put(rs.getString(1), rs.getBoolean(2)); }, factionId);
        Map<String, Map<String, RoleSetting>> roles = new HashMap<>();
        db.query("SELECT crime_key, slot_id, min_cpr, paid FROM oc_role_config WHERE faction_id = ? ORDER BY slot_id", rs -> {
            int min = rs.getInt(3);
            Integer minCpr = rs.wasNull() ? null : min;
            roles.computeIfAbsent(rs.getString(1), k -> new TreeMap<>()).put(rs.getString(2), new RoleSetting(minCpr, rs.getBoolean(4)));
        }, factionId);
        for (var e : blocked.entrySet()) {
            out.put(e.getKey(), new CrimeSetting(e.getValue(), roles.getOrDefault(e.getKey(), Map.of())));
        }
        return out;
    }

    public List<Rule> rules(long factionId) {
        return db.query("SELECT rule_type, params::text FROM oc_priority_rule WHERE faction_id = ? ORDER BY position", (rs, i) -> {
            Map<String, Object> params;
            try {
                params = json.readValue(rs.getString(2), json.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, Object.class));
            } catch (Exception e) {
                params = Map.of();
            }
            return new Rule(rs.getString(1), params);
        }, factionId);
    }

    /** Locks the faction row and checks If-Match (null = no check). */
    private void lockAndCheck(long factionId, Integer expectedVersion) {
        List<Integer> v = db.queryForList("SELECT config_version FROM faction WHERE faction_id = ? FOR UPDATE", Integer.class, factionId);
        if (v.isEmpty()) throw ApiException.notFound("Faction " + factionId + " is not set up");
        if (expectedVersion != null && !expectedVersion.equals(v.get(0))) {
            throw ApiException.conflict("Someone else saved changes. Reload and try again.");
        }
    }

    private int bump(long factionId) {
        return db.queryForObject("UPDATE faction SET config_version = config_version + 1, updated_at = now() WHERE faction_id = ? RETURNING config_version",
                Integer.class, factionId);
    }

    @Transactional
    public int saveCrime(long factionId, String crimeKey, CrimeSetting setting, Integer expectedVersion, Actor actor, boolean writeAudit) {
        var crime = catalogue.find(crimeKey).orElseThrow(() -> ApiException.notFound("Unknown crime: " + crimeKey));
        Set<String> slotIds = new HashSet<>();
        crime.slots().forEach(s -> slotIds.add(s.id()));
        Map<String, RoleSetting> roles = setting.roles() == null ? Map.of() : setting.roles();
        for (var e : roles.entrySet()) {
            if (!slotIds.contains(e.getKey())) throw ApiException.badRequest(crime.name() + " has no slot " + e.getKey());
            Integer m = e.getValue().minCpr();
            if (m != null && (m < 0 || m > 100)) throw ApiException.badRequest("Min CPR must be 0-100");
        }
        lockAndCheck(factionId, expectedVersion);
        CrimeSetting before = crimes(factionId).get(crimeKey);

        db.update("""
                INSERT INTO oc_crime_config (faction_id, crime_key, blocked) VALUES (?, ?, ?)
                ON CONFLICT (faction_id, crime_key) DO UPDATE SET blocked = EXCLUDED.blocked
                """, factionId, crimeKey, setting.blocked());
        db.update("DELETE FROM oc_role_config WHERE faction_id = ? AND crime_key = ?", factionId, crimeKey);
        for (var e : roles.entrySet()) {
            db.update("INSERT INTO oc_role_config (faction_id, crime_key, slot_id, min_cpr, paid) VALUES (?, ?, ?, ?, ?)",
                    factionId, crimeKey, e.getKey(), e.getValue().minCpr(), e.getValue().paid());
        }
        int v = bump(factionId);
        if (writeAudit) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("crime", crime.name());
            d.put("before", before);
            d.put("after", new CrimeSetting(setting.blocked(), new TreeMap<>(roles)));
            audit.log(factionId, actor.playerId(), actor.name(), "CRIME_SAVE", d);
        }
        return v;
    }

    public static void validateRules(List<Rule> rules) {
        Set<String> seen = new HashSet<>();
        for (Rule r : rules) {
            if (r.type() == null || !RULE_TYPES.contains(r.type())) throw ApiException.badRequest("Unknown rule type: " + r.type());
            if (!seen.add(r.type())) throw ApiException.badRequest("Rule used twice: " + r.type());
            if (r.type().equals("PAUSING_WITHIN")) {
                Object h = r.params() == null ? null : r.params().get("hours");
                if (!(h instanceof Number n) || n.intValue() < 1 || n.intValue() > 168) {
                    throw ApiException.badRequest("PAUSING_WITHIN needs hours between 1 and 168");
                }
            }
        }
    }

    @Transactional
    public int saveRules(long factionId, List<Rule> rules, Integer expectedVersion, Actor actor, boolean writeAudit) {
        validateRules(rules);
        lockAndCheck(factionId, expectedVersion);
        List<Rule> before = rules(factionId);
        db.update("DELETE FROM oc_priority_rule WHERE faction_id = ?", factionId);
        int pos = 1;
        for (Rule r : rules) {
            Map<String, Object> params = new LinkedHashMap<>();
            if (r.type().equals("PAUSING_WITHIN")) params.put("hours", ((Number) r.params().get("hours")).intValue());
            try {
                db.update("INSERT INTO oc_priority_rule (faction_id, position, rule_type, params) VALUES (?, ?, ?, ?::jsonb)",
                        factionId, pos++, r.type(), json.writeValueAsString(params));
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }
        int v = bump(factionId);
        if (writeAudit) audit.log(factionId, actor.playerId(), actor.name(), "RULES_SAVE", Map.of("before", before, "after", rules));
        return v;
    }

    /** Replaces this faction's crime and role settings with a copy of another faction's. Rules are left alone. */
    @Transactional
    public int copyFrom(long factionId, long sourceFactionId, Integer expectedVersion, Actor actor) {
        if (factionId == sourceFactionId) throw ApiException.badRequest("Pick a different faction to copy from");
        version(sourceFactionId);
        lockAndCheck(factionId, expectedVersion);
        db.update("DELETE FROM oc_role_config WHERE faction_id = ?", factionId);
        db.update("DELETE FROM oc_crime_config WHERE faction_id = ?", factionId);
        db.update("INSERT INTO oc_crime_config (faction_id, crime_key, blocked) SELECT ?, crime_key, blocked FROM oc_crime_config WHERE faction_id = ?",
                factionId, sourceFactionId);
        db.update("INSERT INTO oc_role_config (faction_id, crime_key, slot_id, min_cpr, paid) SELECT ?, crime_key, slot_id, min_cpr, paid FROM oc_role_config WHERE faction_id = ?",
                factionId, sourceFactionId);
        int v = bump(factionId);
        audit.log(factionId, actor.playerId(), actor.name(), "COPY_FROM", Map.of("sourceFactionId", sourceFactionId));
        return v;
    }

    public boolean hasConfig(long factionId) {
        Integer n = db.queryForObject("SELECT count(*) FROM oc_crime_config WHERE faction_id = ?", Integer.class, factionId);
        Integer r = db.queryForObject("SELECT count(*) FROM oc_priority_rule WHERE faction_id = ?", Integer.class, factionId);
        return (n != null && n > 0) || (r != null && r > 0);
    }

    public static Integer parseIfMatch(String header) {
        if (header == null || header.isBlank() || header.trim().equals("*")) return null;
        String s = header.trim();
        if (s.startsWith("W/")) s = s.substring(2);
        s = s.replace("\"", "");
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("Bad If-Match header");
        }
    }
}
