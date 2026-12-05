package com.dsuttz.ocmanager.service;

import com.dsuttz.ocmanager.api.ApiException;
import com.dsuttz.ocmanager.service.ConfigService.Actor;
import com.dsuttz.ocmanager.service.ConfigService.CrimeSetting;
import com.dsuttz.ocmanager.service.ConfigService.RoleSetting;
import com.dsuttz.ocmanager.service.ConfigService.Rule;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * One-time import of the Family X OC sheet (bundled as import/sheet.tsv).
 * Columns: crime_name, level, role_name, then (min_cpr, Show/Hide) for Cap X, Phoenix X, Med X, Helvete X, Circle X.
 */
@Service
public class SheetImportService {
    private record Target(long factionId, String name, Integer column, Long copyOf, List<Rule> rules) {}

    private static final List<Rule> BUILT_IN = List.of(
            new Rule("PAUSED_FIRST", Map.of()),
            new Rule("PAUSING_WITHIN", Map.of("hours", 24)),
            new Rule("RECRUITING", Map.of()),
            new Rule("EVERYTHING_ELSE", Map.of()));

    private static final List<Rule> CIRCLE = List.of(
            new Rule("PAUSED_FIRST", Map.of()),
            new Rule("HIGHEST_DIFFICULTY_MET", Map.of()),
            new Rule("PAUSING_WITHIN", Map.of("hours", 24)),
            new Rule("RECRUITING", Map.of()),
            new Rule("EVERYTHING_ELSE", Map.of()));

    // Helvete's column is blank in the sheet: it gets a copy of Capacity X so nothing changes for them.
    private static final List<Target> TARGETS = List.of(
            new Target(9357, "Capacity X", 3, null, BUILT_IN),
            new Target(29107, "Phoenix X", 5, null, BUILT_IN),
            new Target(9528, "Med X", 7, null, BUILT_IN),
            new Target(18560, "Helvete X", null, 9357L, BUILT_IN),
            new Target(22932, "Circle X", 11, null, CIRCLE));

    private final JdbcTemplate db;
    private final CatalogueService catalogue;
    private final ConfigService config;
    private final AuditService audit;

    public SheetImportService(JdbcTemplate db, CatalogueService catalogue, ConfigService config, AuditService audit) {
        this.db = db;
        this.catalogue = catalogue;
        this.config = config;
        this.audit = audit;
    }

    @Transactional
    public Map<String, Object> run(boolean force) {
        List<CatalogueService.Crime> crimes = catalogue.list();
        if (crimes.isEmpty()) throw ApiException.badRequest("Crime catalogue is empty: set the service key and refresh it first");
        Map<String, CatalogueService.Crime> byKey = new HashMap<>();
        crimes.forEach(c -> byKey.put(c.key(), c));

        List<String[]> rows = readSheet();
        List<String> warnings = new ArrayList<>();
        Map<String, Object> report = new LinkedHashMap<>();
        Map<Long, Map<String, CrimeSetting>> built = new HashMap<>();

        for (Target t : TARGETS) {
            db.update("INSERT INTO faction (faction_id, name) VALUES (?, ?) ON CONFLICT (faction_id) DO NOTHING", t.factionId(), t.name());
            if (config.hasConfig(t.factionId()) && !force) {
                report.put(t.name(), "skipped: already has settings (use ?force=true to overwrite)");
                continue;
            }
            Map<String, CrimeSetting> settings = t.copyOf() != null
                    ? built.getOrDefault(t.copyOf(), parse(rows, 3, byKey, warnings))
                    : parse(rows, t.column(), byKey, t.column() == 3 ? warnings : new ArrayList<>());
            built.put(t.factionId(), settings);

            db.update("DELETE FROM oc_role_config WHERE faction_id = ?", t.factionId());
            db.update("DELETE FROM oc_crime_config WHERE faction_id = ?", t.factionId());
            for (var e : settings.entrySet()) {
                config.saveCrime(t.factionId(), e.getKey(), e.getValue(), null, Actor.ADMIN, false);
            }
            config.saveRules(t.factionId(), t.rules(), null, Actor.ADMIN, false);

            List<String> blocked = settings.entrySet().stream().filter(e -> e.getValue().blocked())
                    .map(e -> byKey.get(e.getKey()).name()).sorted().toList();
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("crimes", settings.size());
            summary.put("roles", settings.values().stream().mapToInt(s -> s.roles().size()).sum());
            summary.put("blocked", blocked);
            summary.put("rules", t.rules().stream().map(Rule::type).toList());
            audit.log(t.factionId(), null, null, "SHEET_IMPORT", summary);
            report.put(t.name(), summary);
        }
        if (!warnings.isEmpty()) report.put("warnings", warnings);
        return report;
    }

    private Map<String, CrimeSetting> parse(List<String[]> rows, int col, Map<String, CatalogueService.Crime> byKey, List<String> warnings) {
        Map<String, Map<String, RoleSetting>> roles = new LinkedHashMap<>();
        Map<String, List<Boolean>> hidden = new HashMap<>();
        Map<String, List<Integer>> mins = new HashMap<>();

        for (String[] r : rows) {
            String crimeKey = Names.key(cell(r, 0));
            CatalogueService.Crime crime = byKey.get(crimeKey);
            if (crime == null) {
                warnings.add("Unknown crime: " + cell(r, 0));
                continue;
            }
            String roleKey = Names.key(cell(r, 2));
            Optional<CatalogueService.Slot> slot = crime.slots().stream().filter(s -> Names.key(s.label()).equals(roleKey)).findFirst();
            if (slot.isEmpty()) {
                warnings.add("Unknown role: " + crime.name() + " / " + cell(r, 2));
                continue;
            }
            String value = cell(r, col).trim();
            String showHide = cell(r, col + 1).trim();
            if (value.isEmpty()) continue;

            RoleSetting rs;
            if (value.equalsIgnoreCase("UNPAID")) {
                rs = new RoleSetting(null, false);
            } else {
                try {
                    rs = new RoleSetting(Integer.parseInt(value), true);
                } catch (NumberFormatException e) {
                    warnings.add("Bad value '" + value + "': " + crime.name() + " / " + cell(r, 2));
                    continue;
                }
            }
            roles.computeIfAbsent(crimeKey, k -> new TreeMap<>()).put(slot.get().id(), rs);
            hidden.computeIfAbsent(crimeKey, k -> new ArrayList<>()).add(showHide.equalsIgnoreCase("Hide"));
            mins.computeIfAbsent(crimeKey, k -> new ArrayList<>()).add(rs.minCpr());
        }

        Map<String, CrimeSetting> out = new LinkedHashMap<>();
        for (var e : roles.entrySet()) {
            String k = e.getKey();
            // Blocked when every role is Hide, or every role needs 100 CPR (nobody can join either way).
            boolean allHide = hidden.get(k).stream().allMatch(b -> b);
            boolean all100 = mins.get(k).stream().allMatch(m -> m != null && m >= 100);
            out.put(k, new CrimeSetting(allHide || all100, e.getValue()));
        }
        return out;
    }

    private static String cell(String[] r, int i) {
        return i < r.length ? r[i] : "";
    }

    private List<String[]> readSheet() {
        try (var in = new ClassPathResource("import/sheet.tsv").getInputStream()) {
            String[] lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\r?\\n");
            List<String[]> out = new ArrayList<>();
            for (int i = 2; i < lines.length; i++) {
                if (lines[i].isBlank()) continue;
                out.add(lines[i].split("\t", -1));
            }
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("Could not read bundled sheet");
        }
    }
}
