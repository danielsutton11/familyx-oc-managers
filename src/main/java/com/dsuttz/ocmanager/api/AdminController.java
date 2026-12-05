package com.dsuttz.ocmanager.api;

import com.dsuttz.ocmanager.service.*;
import com.dsuttz.ocmanager.torn.TornClient;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Admin-key endpoints: onboarding factions, first editors, the catalogue key and the sheet import. */
@RestController
@RequestMapping("/api/admin")
public class AdminController {
    private final JdbcTemplate db;
    private final EditorService editors;
    private final SecretService secrets;
    private final CatalogueService catalogue;
    private final SheetImportService importer;
    private final AuditService audit;

    public AdminController(JdbcTemplate db, EditorService editors, SecretService secrets, CatalogueService catalogue,
                           SheetImportService importer, AuditService audit) {
        this.db = db;
        this.editors = editors;
        this.secrets = secrets;
        this.catalogue = catalogue;
        this.importer = importer;
        this.audit = audit;
    }

    public record FactionRequest(Long factionId, String name, Boolean active) {}
    public record EditorRequest(long playerId, String playerName) {}
    public record KeyRequest(String apiKey) {}

    @GetMapping("/factions")
    public List<Map<String, Object>> factions() {
        return db.queryForList("""
                SELECT f.faction_id AS "factionId", f.name, f.active, f.config_version AS "version",
                       (SELECT count(*) FROM faction_editor e WHERE e.faction_id = f.faction_id) AS editors,
                       (SELECT count(*) FROM oc_crime_config c WHERE c.faction_id = f.faction_id) AS "configuredCrimes"
                FROM faction f ORDER BY f.name
                """);
    }

    @PostMapping("/factions")
    public Map<String, Object> createFaction(@RequestBody FactionRequest body) {
        if (body.factionId() == null || body.factionId() <= 0 || body.name() == null || body.name().isBlank()) {
            throw ApiException.badRequest("factionId and name are required");
        }
        int n = db.update("INSERT INTO faction (faction_id, name) VALUES (?, ?) ON CONFLICT (faction_id) DO NOTHING",
                body.factionId(), body.name().trim());
        if (n == 0) throw ApiException.conflict("Faction " + body.factionId() + " already exists");
        audit.log(body.factionId(), null, null, "FACTION_CREATE", Map.of("name", body.name().trim()));
        return Map.of("factionId", body.factionId(), "name", body.name().trim(), "active", true);
    }

    @PatchMapping("/factions/{factionId}")
    public Map<String, Object> updateFaction(@PathVariable long factionId, @RequestBody FactionRequest body) {
        if (body.name() != null && !body.name().isBlank()) {
            db.update("UPDATE faction SET name = ? WHERE faction_id = ?", body.name().trim(), factionId);
        }
        if (body.active() != null) {
            db.update("UPDATE faction SET active = ? WHERE faction_id = ?", body.active(), factionId);
        }
        List<Map<String, Object>> row = db.queryForList("SELECT faction_id AS \"factionId\", name, active FROM faction WHERE faction_id = ?", factionId);
        if (row.isEmpty()) throw ApiException.notFound("Faction " + factionId + " is not set up");
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("name", body.name());
        d.put("active", body.active());
        audit.log(factionId, null, null, "FACTION_UPDATE", d);
        return row.get(0);
    }

    @PostMapping("/factions/{factionId}/editors")
    public List<Map<String, Object>> addEditor(@PathVariable long factionId, @RequestBody EditorRequest body) {
        Integer exists = db.queryForObject("SELECT count(*) FROM faction WHERE faction_id = ?", Integer.class, factionId);
        if (exists == null || exists == 0) throw ApiException.notFound("Faction " + factionId + " is not set up");
        editors.add(factionId, body.playerId(), body.playerName(), null, null);
        return editors.list(factionId);
    }

    @DeleteMapping("/factions/{factionId}/editors/{playerId}")
    public List<Map<String, Object>> removeEditor(@PathVariable long factionId, @PathVariable long playerId) {
        editors.remove(factionId, playerId, null, null);
        return editors.list(factionId);
    }

    /** Stores the Torn key used for the daily catalogue fetch (encrypted), then fetches straight away to prove it works. */
    @PutMapping("/service-key")
    public Map<String, Object> serviceKey(@RequestBody KeyRequest body) {
        String key = body == null || body.apiKey() == null ? "" : body.apiKey().trim();
        if (!key.matches("[A-Za-z0-9]{16}")) throw ApiException.badRequest("That doesn't look like a Torn API key");
        secrets.put(SecretService.CATALOGUE_KEY, key);
        return refreshCatalogue();
    }

    @PostMapping("/catalogue/refresh")
    public Map<String, Object> refreshCatalogue() {
        try {
            int n = catalogue.refresh();
            return Map.of("crimes", n, "fetchedAt", String.valueOf(catalogue.lastFetched()));
        } catch (TornClient.TornException e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "torn_error", "Torn API: " + e.getMessage());
        } catch (IllegalStateException e) {
            throw ApiException.badRequest(e.getMessage());
        }
    }

    @PostMapping("/import")
    public Map<String, Object> importSheet(@RequestParam(defaultValue = "false") boolean force) {
        return importer.run(force);
    }
}
