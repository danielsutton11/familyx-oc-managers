package com.dsuttz.ocmanager.service;

import com.dsuttz.ocmanager.api.ApiException;
import com.dsuttz.ocmanager.security.Member;
import com.dsuttz.ocmanager.torn.TornClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class EditorService {
    private static final Logger log = LoggerFactory.getLogger(EditorService.class);
    private final JdbcTemplate db;
    private final AuditService audit;
    private final TornClient torn;
    private final SecretService secrets;

    public EditorService(JdbcTemplate db, AuditService audit, TornClient torn, SecretService secrets) {
        this.db = db;
        this.audit = audit;
        this.torn = torn;
        this.secrets = secrets;
    }

    /**
     * Current Torn name for a player, using the service's Torn key.
     * Throws 400 if Torn says the ID doesn't exist; returns null if Torn can't be asked right now.
     */
    public String lookupName(long playerId) {
        String key;
        try {
            key = secrets.get(SecretService.CATALOGUE_KEY);
        } catch (Exception e) {
            return null;
        }
        if (key == null) return null;
        try {
            return torn.playerName(key, playerId);
        } catch (TornClient.TornException e) {
            if (e.isBadId()) throw ApiException.badRequest("There's no Torn player with ID " + playerId);
            log.warn("Name lookup for {} failed: {}", playerId, e.getMessage());
            return null;
        }
    }

    public boolean isEditor(long factionId, long playerId) {
        Integer n = db.queryForObject("SELECT count(*) FROM faction_editor WHERE faction_id = ? AND player_id = ?",
                Integer.class, factionId, playerId);
        return n != null && n > 0;
    }

    /** Checked against the table on every write, so removing an editor takes effect at once. */
    public void requireEditor(Member m) {
        if (!isEditor(m.factionId(), m.playerId())) throw ApiException.forbidden("Only your faction's OC editors can do this");
    }

    /** Editors, filling in any names not stored yet (e.g. added before name lookup existed). */
    public List<Map<String, Object>> list(long factionId) {
        List<Long> missing = db.queryForList("SELECT player_id FROM faction_editor WHERE faction_id = ? AND (player_name IS NULL OR player_name = '')",
                Long.class, factionId);
        for (Long id : missing) {
            try {
                String name = lookupName(id);
                if (name != null) db.update("UPDATE faction_editor SET player_name = ? WHERE faction_id = ? AND player_id = ?", name, factionId, id);
            } catch (ApiException ignored) {
                // Unknown ID: leave it unnamed.
            }
        }
        return db.query("SELECT player_id, player_name, added_by, added_at FROM faction_editor WHERE faction_id = ? ORDER BY added_at",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("playerId", rs.getLong(1));
                    m.put("playerName", rs.getString(2));
                    long by = rs.getLong(3);
                    m.put("addedBy", rs.wasNull() ? null : by);
                    m.put("addedAt", rs.getTimestamp(4).toInstant().toString());
                    return m;
                }, factionId);
    }

    @Transactional
    public void add(long factionId, long playerId, String playerName, Long actorId, String actorName) {
        if (playerId <= 0) throw ApiException.badRequest("playerId is required");
        if (playerName == null || playerName.isBlank()) playerName = lookupName(playerId);
        db.update("""
                INSERT INTO faction_editor (faction_id, player_id, player_name, added_by) VALUES (?, ?, ?, ?)
                ON CONFLICT (faction_id, player_id) DO UPDATE SET player_name = COALESCE(EXCLUDED.player_name, faction_editor.player_name)
                """, factionId, playerId, playerName, actorId);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("playerId", playerId);
        d.put("playerName", playerName);
        audit.log(factionId, actorId, actorName, "EDITOR_ADD", d);
    }

    @Transactional
    public void remove(long factionId, long playerId, Long actorId, String actorName) {
        Integer count = db.queryForObject("SELECT count(*) FROM faction_editor WHERE faction_id = ?", Integer.class, factionId);
        if (!isEditor(factionId, playerId)) throw ApiException.notFound("That player is not an editor");
        if (count != null && count <= 1) throw ApiException.badRequest("Can't remove the last editor");
        db.update("DELETE FROM faction_editor WHERE faction_id = ? AND player_id = ?", factionId, playerId);
        audit.log(factionId, actorId, actorName, "EDITOR_REMOVE", Map.of("playerId", playerId));
    }
}
