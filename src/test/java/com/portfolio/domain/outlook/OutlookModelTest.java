package com.portfolio.domain.outlook;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The small value types around the engine: classes, assumption sets, settings, books, positions. */
class OutlookModelTest {

    @Test
    void marketClassOrderIsTheCorrelationMatrixOrder() {
        // Reordering a constant would silently re-pair every return with another class's vol.
        assertEquals(List.of(OutlookClass.TECH, OutlookClass.US_EQUAL_WEIGHT, OutlookClass.DEVELOPED_EX_US,
                OutlookClass.UK_EQUITIES, OutlookClass.EMERGING_MARKETS, OutlookClass.SMALL_CAP_VALUE,
                OutlookClass.HEALTHCARE, OutlookClass.REITS, OutlookClass.GOLD, OutlookClass.GILT_FUND),
                OutlookClass.MARKET);
        assertEquals(10, OutlookClass.MARKET_COUNT);
        assertFalse(OutlookClass.CASH.isMarket());
        assertThrows(IllegalStateException.class, OutlookClass.CASH::index);
        assertEquals(3, OutlookClass.UK_EQUITIES.index());
        assertEquals("Small-cap value", OutlookClass.SMALL_CAP_VALUE.label());
        assertSame(OutlookClass.GILT_FUND, OutlookClass.parse(" gilt_fund "));
        assertNull(OutlookClass.parse("BONDS"));
        assertNull(OutlookClass.parse(null));
    }

    @Test
    void theBuiltInSetsCarryTheSpecifiedNumbers() {
        assertEquals(0.0675, AssumptionSet.CONSENSUS.returnOf(OutlookClass.UK_EQUITIES), 1e-12);
        assertEquals(0.08, AssumptionSet.TECH_FRIENDLY.returnOf(OutlookClass.TECH), 1e-12);
        assertEquals(0.02, AssumptionSet.VALUATION_BEAR.returnOf(OutlookClass.TECH), 1e-12);
        for (AssumptionSet s : AssumptionSet.BUILT_IN) {
            assertEquals(0.26, s.volOf(OutlookClass.TECH), 1e-12);
            assertEquals(0.07, s.volOf(OutlookClass.GILT_FUND), 1e-12);
            assertEquals(0.054, s.returnOf(OutlookClass.GILT_FUND), 1e-12);
        }
        assertSame(AssumptionSet.TECH_FRIENDLY, AssumptionSet.byId("Tech-Friendly"));
        assertNull(AssumptionSet.byId("bull"));
        assertNull(AssumptionSet.byId(null));
        assertEquals("Consensus", AssumptionSet.CONSENSUS.toString());
    }

    @Test
    void anAssumptionSetIsImmutableAndValidated() {
        double[] r = AssumptionSet.CONSENSUS.returns();
        r[0] = 9;
        assertEquals(0.05, AssumptionSet.CONSENSUS.returnOf(OutlookClass.TECH), 1e-12);
        AssumptionSet copy = new AssumptionSet("consensus", "Consensus",
                AssumptionSet.CONSENSUS.returns(), AssumptionSet.CONSENSUS.vols());
        assertEquals(AssumptionSet.CONSENSUS, copy);
        assertEquals(AssumptionSet.CONSENSUS.hashCode(), copy.hashCode());
        assertNotEquals(AssumptionSet.CONSENSUS, AssumptionSet.VALUATION_BEAR);
        assertEquals("x", new AssumptionSet("x", null, new double[10], new double[10]).label());

        assertThrows(IllegalArgumentException.class, () -> new AssumptionSet("", "x", new double[10], new double[10]));
        assertThrows(IllegalArgumentException.class, () -> new AssumptionSet("x", "x", new double[9], new double[10]));
        assertThrows(IllegalArgumentException.class, () -> new AssumptionSet("x", "x", new double[10], null));
        double[] bad = new double[10];
        bad[2] = -1;
        assertThrows(IllegalArgumentException.class, () -> new AssumptionSet("x", "x", bad, new double[10]));
        double[] badVol = new double[10];
        badVol[2] = Double.NaN;
        assertThrows(IllegalArgumentException.class, () -> new AssumptionSet("x", "x", new double[10], badVol));
    }

    @Test
    void settingsAreValidated() {
        assertEquals(10, Settings.DEFAULT.horizonYears());
        assertEquals(Math.pow(1.03, 10), Settings.DEFAULT.deflator(), 1e-12);
        assertThrows(IllegalArgumentException.class, () -> new Settings(null, 10, 0.04, 0.03, 0.05));
        assertThrows(IllegalArgumentException.class, () -> new Settings(AssumptionSet.CONSENSUS, 0, 0.04, 0.03, 0.05));
        assertThrows(IllegalArgumentException.class, () -> new Settings(AssumptionSet.CONSENSUS, 31, 0.04, 0.03, 0.05));
        assertThrows(IllegalArgumentException.class, () -> new Settings(AssumptionSet.CONSENSUS, 10, 0.6, 0.03, 0.05));
        assertThrows(IllegalArgumentException.class, () -> new Settings(AssumptionSet.CONSENSUS, 10, 0.04, Double.NaN, 0.05));
        assertThrows(IllegalArgumentException.class, () -> new Settings(AssumptionSet.CONSENSUS, 10, 0.04, 0.03, -0.5));
    }

    @Test
    void aBondGrowsAtItsYieldThenAtTheCashRate() {
        Book.Bond b = new Book.Bond("g", 100, 0.05, 2);
        assertEquals(100 * 1.05, b.valueAt(1, 0.04), 1e-9);
        assertEquals(100 * 1.05 * 1.05 * 1.04, b.valueAt(3, 0.04), 1e-9);
        assertEquals(0, new Book.Bond("due", 1, 0.05, -1).yearsToMaturity(), "a past maturity is due now");
        assertThrows(IllegalArgumentException.class, () -> new Book.Bond("g", Double.NaN, 0.05, 2));
        assertThrows(IllegalArgumentException.class, () -> new Book.Bond("g", 1, -1, 2));
        assertThrows(IllegalArgumentException.class, () -> new Book.Bond("g", 1, 0.05, Double.POSITIVE_INFINITY));
    }

    @Test
    void aBookAddsUpAndKeepsItsOwnArrays() {
        Book b = Book.of(Map.of(OutlookClass.TECH, 10.0, OutlookClass.CASH, 5.0),
                List.of(new Book.Bond("g", 20, 0.05, 1)));
        assertEquals(35, b.totalGbp(), 1e-12);
        assertEquals(10, b.market(0), 1e-12);
        b.marketGbp()[0] = 99;
        assertEquals(10, b.market(0), 1e-12);
        assertEquals(5 * 1.04 + 20 * 1.05, b.riskFreeValueAt(1, 0.04), 1e-9);
        assertEquals(List.of(), new Book(new double[10], 0, null).bonds());
        assertThrows(IllegalArgumentException.class, () -> new Book(new double[3], 0, List.of()));
        Map<OutlookClass, Double> withNull = new java.util.EnumMap<>(OutlookClass.class);
        withNull.put(OutlookClass.GOLD, null);
        assertEquals(0, Book.of(withNull, List.of()).totalGbp());
    }

    @Test
    void positionsCollapseIntoABook() {
        List<Position> ps = List.of(
                Position.mapped("A", "A", 100, Map.of(OutlookClass.TECH, 0.5, OutlookClass.CASH, 0.5)),
                Position.bond("G", "G", 40, 0.05, 3));
        Book b = Position.toBook(ps);
        assertEquals(50, b.market(OutlookClass.TECH.index()), 1e-12);
        assertEquals(50, b.cashGbp(), 1e-12);
        assertEquals(1, b.bonds().size());
        assertEquals(40, Position.exposures(ps).get(Position.BONDS), 1e-12);
        assertEquals(0, Position.exposures(ps).get("GOLD"), 1e-12);
        assertTrue(ps.get(1).isBond());
        assertEquals(0, ps.get(1).exposureTo(OutlookClass.TECH));
        assertEquals(20, ps.get(1).resized(20).bond().gbp(), 1e-12);
        assertEquals("X", new Position("X", null, 1, Map.of(OutlookClass.GOLD, 1.0), null).label());
        assertThrows(IllegalArgumentException.class, () -> Position.mapped("", "x", 1, Map.of(OutlookClass.GOLD, 1.0)));
        assertThrows(IllegalArgumentException.class, () -> Position.mapped("X", "x", 1, Map.of()));
    }
}
