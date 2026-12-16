package com.portfolio.persistence;

import com.portfolio.domain.outlook.OutlookClass;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutlookMappingRepositoryTest {

    @TempDir
    Path dbDir;

    @Test
    void savesReplacesAndDeletesASplit() {
        OutlookMappingRepository repo = new OutlookMappingRepository(new JdbcConnectionFactory(dbDir));
        assertTrue(repo.loadAll().isEmpty());

        repo.save("MCTS", Map.of(OutlookClass.TECH, 0.32, OutlookClass.EMERGING_MARKETS, 0.68));
        repo.save("HICL", Map.of(OutlookClass.REITS, 1.0));
        Map<String, Map<OutlookClass, Double>> all = repo.loadAll();
        assertEquals(2, all.size());
        assertEquals(0.68, all.get("MCTS").get(OutlookClass.EMERGING_MARKETS), 1e-12);

        // A save replaces the whole split, it does not merge into it.
        Map<OutlookClass, Double> again = new EnumMap<>(OutlookClass.class);
        again.put(OutlookClass.EMERGING_MARKETS, 1.0);
        again.put(OutlookClass.GOLD, 0.0);
        again.put(OutlookClass.CASH, null);
        repo.save("MCTS", again);
        assertEquals(Map.of(OutlookClass.EMERGING_MARKETS, 1.0), repo.loadAll().get("MCTS"),
                "zero and missing shares are not stored");

        repo.delete("MCTS");
        assertFalse(repo.loadAll().containsKey("MCTS"));
        assertTrue(repo.loadAll().containsKey("HICL"));
    }

    @Test
    void aStoredClassTheEnumNoLongerHasDropsThatSymbolsSplit() throws Exception {
        JdbcConnectionFactory cf = new JdbcConnectionFactory(dbDir);
        OutlookMappingRepository repo = new OutlookMappingRepository(cf);
        repo.save("XWIS", Map.of(OutlookClass.US_EQUAL_WEIGHT, 0.7, OutlookClass.DEVELOPED_EX_US, 0.3));
        repo.save("SGLN", Map.of(OutlookClass.GOLD, 1.0));
        try (Connection c = cf.open(); Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE outlook_class_mapping SET class = 'GLOBAL' "
                    + "WHERE symbol = 'XWIS' AND class = 'DEVELOPED_EX_US'");
        }
        Map<String, Map<OutlookClass, Double>> all = repo.loadAll();
        assertFalse(all.containsKey("XWIS"), "a partial split would no longer sum to one");
        assertTrue(all.containsKey("SGLN"));
    }

    @Test
    void aWriteToAnUnusableDatabaseThrows() throws Exception {
        JdbcConnectionFactory cf = new JdbcConnectionFactory(dbDir);
        OutlookMappingRepository repo = new OutlookMappingRepository(cf);
        try (Connection c = cf.open(); Statement st = c.createStatement()) {
            st.executeUpdate("DROP TABLE outlook_class_mapping");
        }
        assertThrows(IllegalStateException.class, () -> repo.save("X", Map.of(OutlookClass.GOLD, 1.0)));
        assertThrows(IllegalStateException.class, () -> repo.delete("X"));
        assertTrue(repo.loadAll().isEmpty(), "a read degrades to empty");
    }
}
