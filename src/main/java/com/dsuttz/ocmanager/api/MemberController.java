package com.dsuttz.ocmanager.api;

import com.dsuttz.ocmanager.security.Member;
import com.dsuttz.ocmanager.service.*;
import com.dsuttz.ocmanager.service.ConfigService.Actor;
import com.dsuttz.ocmanager.service.ConfigService.CrimeSetting;
import com.dsuttz.ocmanager.service.ConfigService.Rule;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Endpoints for signed-in members. Everything acts on the faction in the caller's token. */
@RestController
@RequestMapping("/api")
public class MemberController {
    private final CatalogueService catalogue;
    private final ConfigService config;
    private final EditorService editors;
    private final AuditService audit;
    private final org.springframework.jdbc.core.JdbcTemplate db;

    public MemberController(CatalogueService catalogue, ConfigService config, EditorService editors, AuditService audit,
                            org.springframework.jdbc.core.JdbcTemplate db) {
        this.catalogue = catalogue;
        this.config = config;
        this.editors = editors;
        this.audit = audit;
        this.db = db;
    }

    private static Actor actor(Member m) {
        return new Actor(m.playerId(), m.name());
    }

    private static ResponseEntity<Map<String, Object>> saved(int version) {
        return ResponseEntity.ok().eTag("\"" + version + "\"").body(Map.of("version", version));
    }

    @GetMapping("/catalogue")
    public ResponseEntity<Map<String, Object>> catalogue(@RequestHeader(value = "If-None-Match", required = false) String inm) {
        Instant fetched = catalogue.lastFetched();
        String etag = "\"" + (fetched == null ? 0 : fetched.getEpochSecond()) + "\"";
        if (etag.equals(inm)) return ResponseEntity.status(304).eTag(etag).build();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("fetchedAt", fetched == null ? null : fetched.toString());
        body.put("crimes", catalogue.list());
        return ResponseEntity.ok().eTag(etag).body(body);
    }

    @GetMapping("/config")
    public ResponseEntity<Map<String, Object>> config(@RequestAttribute(Member.ATTR) Member m,
                                                      @RequestHeader(value = "If-None-Match", required = false) String inm) {
        String etag = "\"" + config.version(m.factionId()) + "\"";
        if (etag.equals(inm)) return ResponseEntity.status(304).eTag(etag).build();
        Map<String, Object> body = config.read(m.factionId());
        body.put("isEditor", editors.isEditor(m.factionId(), m.playerId()));
        return ResponseEntity.ok().eTag("\"" + body.get("version") + "\"").body(body);
    }

    @PutMapping("/config/crimes/{crimeKey}")
    public ResponseEntity<Map<String, Object>> saveCrime(@RequestAttribute(Member.ATTR) Member m, @PathVariable String crimeKey,
                                                         @RequestBody CrimeSetting body,
                                                         @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        editors.requireEditor(m);
        return saved(config.saveCrime(m.factionId(), Names.key(crimeKey), body, ConfigService.parseIfMatch(ifMatch), actor(m), true));
    }

    @PutMapping("/config/rules")
    public ResponseEntity<Map<String, Object>> saveRules(@RequestAttribute(Member.ATTR) Member m, @RequestBody List<Rule> body,
                                                         @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        editors.requireEditor(m);
        return saved(config.saveRules(m.factionId(), body, ConfigService.parseIfMatch(ifMatch), actor(m), true));
    }

    @PostMapping("/config/copy-from/{sourceFactionId}")
    public ResponseEntity<Map<String, Object>> copyFrom(@RequestAttribute(Member.ATTR) Member m, @PathVariable long sourceFactionId,
                                                        @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        editors.requireEditor(m);
        return saved(config.copyFrom(m.factionId(), sourceFactionId, ConfigService.parseIfMatch(ifMatch), actor(m)));
    }

    /** Other active factions on the service with settings to copy (for "Copy from faction"). Editors only. */
    @GetMapping("/factions")
    public List<Map<String, Object>> factions(@RequestAttribute(Member.ATTR) Member m) {
        editors.requireEditor(m);
        return db.queryForList("""
                SELECT f.faction_id AS "factionId", f.name,
                       (SELECT count(*) FROM oc_crime_config c WHERE c.faction_id = f.faction_id) AS "configuredCrimes"
                FROM faction f WHERE f.active AND f.faction_id <> ? ORDER BY f.name
                """, m.factionId());
    }

    public record EditorRequest(long playerId, String playerName) {}

    @GetMapping("/editors")
    public List<Map<String, Object>> editors(@RequestAttribute(Member.ATTR) Member m) {
        editors.requireEditor(m);
        return editors.list(m.factionId());
    }

    @PostMapping("/editors")
    public List<Map<String, Object>> addEditor(@RequestAttribute(Member.ATTR) Member m, @RequestBody EditorRequest body) {
        editors.requireEditor(m);
        editors.add(m.factionId(), body.playerId(), body.playerName(), m.playerId(), m.name());
        return editors.list(m.factionId());
    }

    @DeleteMapping("/editors/{playerId}")
    public List<Map<String, Object>> removeEditor(@RequestAttribute(Member.ATTR) Member m, @PathVariable long playerId) {
        editors.requireEditor(m);
        editors.remove(m.factionId(), playerId, m.playerId(), m.name());
        return editors.list(m.factionId());
    }

    @GetMapping("/audit")
    public List<Map<String, Object>> audit(@RequestAttribute(Member.ATTR) Member m,
                                           @RequestParam(required = false) Long before,
                                           @RequestParam(defaultValue = "50") int limit) {
        editors.requireEditor(m);
        return audit.page(m.factionId(), before, limit);
    }
}
