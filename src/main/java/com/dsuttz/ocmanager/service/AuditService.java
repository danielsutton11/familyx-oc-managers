package com.dsuttz.ocmanager.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class AuditService {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public AuditService(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    /** actorId/actorName null = done with the admin key. */
    public void log(long factionId, Long actorId, String actorName, String action, Object detail) {
        try {
            db.update("INSERT INTO audit_log (faction_id, actor_id, actor_name, action, detail) VALUES (?, ?, ?, ?, ?::jsonb)",
                    factionId, actorId, actorName, action, json.writeValueAsString(detail));
        } catch (Exception e) {
            throw new IllegalStateException("Could not write audit entry");
        }
    }

    public List<Map<String, Object>> page(long factionId, Long before, int limit) {
        int n = Math.max(1, Math.min(limit, 100));
        String sql = "SELECT id, actor_id, actor_name, action, detail::text AS detail, at FROM audit_log WHERE faction_id = ?"
                + (before != null ? " AND id < ?" : "") + " ORDER BY id DESC LIMIT " + n;
        Object[] args = before != null ? new Object[]{factionId, before} : new Object[]{factionId};
        return db.query(sql, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            long actor = rs.getLong("actor_id");
            m.put("actorId", rs.wasNull() ? null : actor);
            m.put("actorName", rs.getString("actor_name") == null ? "Admin" : rs.getString("actor_name"));
            m.put("action", rs.getString("action"));
            try {
                m.put("detail", json.readTree(rs.getString("detail")));
            } catch (Exception e) {
                m.put("detail", null);
            }
            m.put("at", rs.getTimestamp("at").toInstant().toString());
            return m;
        }, args);
    }
}
