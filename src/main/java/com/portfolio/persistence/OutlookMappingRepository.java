package com.portfolio.persistence;

import com.portfolio.domain.outlook.OutlookClass;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The user's own class mappings for the Outlook simulator: per holding, a split across
 * {@link OutlookClass}es that replaces the derived default. One row per (symbol, class).
 *
 * <p>Only overrides live here. The default is derived afresh on every read from what the app
 * already knows about the holding, so it follows the look-through as funds change — storing it
 * too would freeze it. An override is a declaration and nothing re-derives it, which is why the
 * table is in the backup.
 *
 * <p>A stored class name the enum no longer has is skipped with a warning rather than failing the
 * read; the rest of that symbol's split is then dropped too, since a partial split no longer sums
 * to one.
 */
public class OutlookMappingRepository {

    private static final Logger log = LoggerFactory.getLogger(OutlookMappingRepository.class);

    private static final String CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS outlook_class_mapping (
                symbol     TEXT NOT NULL,
                class      TEXT NOT NULL,
                weight     REAL NOT NULL,
                updated_at TEXT NOT NULL,
                PRIMARY KEY (symbol, class)
            )""";

    private final JdbcConnectionFactory connections;

    public OutlookMappingRepository(JdbcConnectionFactory connections) {
        this.connections = connections;
        try (Connection conn = connections.open(); Statement ddl = conn.createStatement()) {
            ddl.execute(CREATE_TABLE);
        } catch (Exception e) {
            throw new IllegalStateException("Could not initialise outlook_class_mapping table", e);
        }
    }

    /** symbol → class → weight. Empty when nothing is stored or the read fails. */
    public Map<String, Map<OutlookClass, Double>> loadAll() {
        Map<String, Map<OutlookClass, Double>> out = new LinkedHashMap<>();
        Map<String, Boolean> broken = new LinkedHashMap<>();
        if (!connections.dbExists()) return out;
        try (Connection conn = connections.open();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT symbol, class, weight FROM outlook_class_mapping ORDER BY symbol, class")) {
            while (rs.next()) {
                String symbol = rs.getString(1);
                OutlookClass cls = OutlookClass.parse(rs.getString(2));
                if (cls == null) {
                    log.warn("Outlook mapping for {} names an unknown class '{}' — ignoring that mapping",
                            symbol, rs.getString(2));
                    broken.put(symbol, true);
                    continue;
                }
                out.computeIfAbsent(symbol, k -> new EnumMap<>(OutlookClass.class)).put(cls, rs.getDouble(3));
            }
        } catch (Exception e) {
            log.warn("Could not load outlook class mappings", e);
            return new LinkedHashMap<>();
        }
        broken.keySet().forEach(out::remove);
        return out;
    }

    /** Replaces the stored split for {@code symbol}. Throws on failure — this is a write path. */
    public void save(String symbol, Map<OutlookClass, Double> weights) {
        String now = Instant.now().toString();
        try (Connection conn = connections.open()) {
            conn.setAutoCommit(false);
            try (PreparedStatement del = conn.prepareStatement(
                         "DELETE FROM outlook_class_mapping WHERE symbol = ?");
                 PreparedStatement ins = conn.prepareStatement(
                         "INSERT INTO outlook_class_mapping (symbol, class, weight, updated_at) VALUES (?, ?, ?, ?)")) {
                del.setString(1, symbol);
                del.executeUpdate();
                for (Map.Entry<OutlookClass, Double> e : weights.entrySet()) {
                    if (e.getValue() == null || e.getValue() <= 0) continue;
                    ins.setString(1, symbol);
                    ins.setString(2, e.getKey().name());
                    ins.setDouble(3, e.getValue());
                    ins.setString(4, now);
                    ins.addBatch();
                }
                ins.executeBatch();
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not save the outlook mapping for " + symbol, e);
        }
    }

    /** Drops the override, so the derived default applies again. Throws on failure. */
    public void delete(String symbol) {
        try (Connection conn = connections.open();
             PreparedStatement del = conn.prepareStatement("DELETE FROM outlook_class_mapping WHERE symbol = ?")) {
            del.setString(1, symbol);
            del.executeUpdate();
        } catch (Exception e) {
            throw new IllegalStateException("Could not reset the outlook mapping for " + symbol, e);
        }
    }
}
