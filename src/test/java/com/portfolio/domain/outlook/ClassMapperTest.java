package com.portfolio.domain.outlook;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassMapperTest {

    private final ClassMapper mapper = new ClassMapper();

    private static ClassMapper.Facts stock(String symbol, double tech, String country, String ccy) {
        return new ClassMapper.Facts(symbol, false, tech, 0, 0, country, ccy, Map.of(), true);
    }

    private static ClassMapper.Facts fund(String symbol, double tech, double healthcare,
                                          Map<String, Double> named) {
        return new ClassMapper.Facts(symbol, true, tech, healthcare, 0, null, "GBp", named, true);
    }

    @Test
    void wrappersArePlacedByWhatTheyAre() {
        ClassMapper.Mapping cash = mapper.defaultFor(stock("CSH2", 0.3, null, "GBp"));
        assertEquals(Map.of(OutlookClass.CASH, 1.0), cash.weights(),
                "a swap-based cash fund is cash, whatever basket it swaps away");
        assertEquals("Money-market / T-bill fund", cash.reason());

        ClassMapper.Mapping dollars = mapper.defaultFor(stock("IB01", 0, null, "USD"));
        assertEquals(Map.of(OutlookClass.CASH, 1.0), dollars.weights());
        assertTrue(dollars.reason().contains("USD") && dollars.reason().contains("no currency risk"),
                dollars.reason());

        assertEquals(Map.of(OutlookClass.GOLD, 1.0), mapper.defaultFor(stock("SGLN", 0, null, "GBp")).weights());
        assertEquals(Map.of(OutlookClass.GILT_FUND, 1.0), mapper.defaultFor(stock("IGLT", 0, null, "GBp")).weights());
    }

    @Test
    void anAiTechStockIsAllTech() {
        ClassMapper.Mapping m = mapper.defaultFor(stock("GOOG", 1.0, "United States", "USD"));
        assertEquals(Map.of(OutlookClass.TECH, 1.0), m.weights());
        assertEquals("AI/Tech theme", m.reason());
        // Tech outranks region: a Taiwanese chipmaker is Tech, not emerging markets.
        assertEquals(Map.of(OutlookClass.TECH, 1.0),
                mapper.defaultFor(stock("TSM", 1.0, "Taiwan", "USD")).weights());
    }

    @Test
    void aStockIsPlacedByItsCountry() {
        assertEquals(Map.of(OutlookClass.UK_EQUITIES, 1.0),
                mapper.defaultFor(stock("BARC", 0, "United Kingdom", "GBp")).weights());
        assertEquals(Map.of(OutlookClass.US_EQUAL_WEIGHT, 1.0),
                mapper.defaultFor(stock("V", 0, "United States", "USD")).weights());
        ClassMapper.Mapping bnp = mapper.defaultFor(stock("BNP", 0, "France", "EUR"));
        assertEquals(Map.of(OutlookClass.DEVELOPED_EX_US, 1.0), bnp.weights());
        assertEquals("country: France", bnp.reason());
        assertEquals(Map.of(OutlookClass.EMERGING_MARKETS, 1.0),
                mapper.defaultFor(stock("PBR", 0, "Brazil", "USD")).weights());
    }

    @Test
    void healthcareAndPropertyHoldingsGoToTheirOwnClasses() {
        ClassMapper.Facts azn = new ClassMapper.Facts("AZN", false, 0, 1, 0, "United Kingdom", "GBp", Map.of(), true);
        assertEquals(Map.of(OutlookClass.HEALTHCARE, 1.0), mapper.defaultFor(azn).weights(),
                "sector outranks country");
        ClassMapper.Facts reit = new ClassMapper.Facts("LMP", false, 0, 0, 1, "United Kingdom", "GBp", Map.of(), true);
        assertEquals(Map.of(OutlookClass.REITS, 1.0), mapper.defaultFor(reit).weights());
        ClassMapper.Mapping healthFund = mapper.defaultFor(fund("XDWH", 0, 1.0, Map.of()));
        assertEquals(Map.of(OutlookClass.HEALTHCARE, 1.0), healthFund.weights());
        assertEquals("healthcare fund", healthFund.reason());
    }

    @Test
    void onlyTechIsCarvedOutOfAMixedFund() {
        // EQQQ-like: 69% Tech by look-through, 5% healthcare inside it, named holdings all US.
        ClassMapper.Mapping m = mapper.defaultFor(fund("EQQQ", 0.69, 0.05,
                Map.of("United States", 0.46)));
        assertEquals(0.69, m.weights().get(OutlookClass.TECH), 1e-12);
        assertEquals(0.31, m.weights().get(OutlookClass.US_EQUAL_WEIGHT), 1e-12);
        assertNull(m.weights().get(OutlookClass.HEALTHCARE), "the fund's healthcare slice stays in its region");
        assertEquals("Tech 69% by AI/Tech look-through; rest US equal-weight by its named holdings (46% of the fund)",
                m.reason());
    }

    @Test
    void aFundsRemainderIsSplitByTheCountriesOfItsNamedHoldings() {
        ClassMapper.Mapping m = mapper.defaultFor(fund("XWIS", 0, 0,
                Map.of("United States", 0.21, "Germany", 0.06, "France", 0.03, "Bermuda", 0.02)));
        assertEquals(0.7, m.weights().get(OutlookClass.US_EQUAL_WEIGHT), 1e-12);
        assertEquals(0.3, m.weights().get(OutlookClass.DEVELOPED_EX_US), 1e-12);
        assertEquals(1.0, m.weights().values().stream().mapToDouble(Double::doubleValue).sum(), 1e-12);
        assertTrue(m.reason().contains("30% of the fund"), "Bermuda is on neither list, so not counted: " + m.reason());
    }

    @Test
    void aFundWhoseNamedHoldingsCoverTooLittleIsUnmappedNotGuessed() {
        ClassMapper.Mapping m = mapper.defaultFor(fund("RBTX", 0.73, 0.03, Map.of("Japan", 0.059)));
        assertFalse(m.resolved());
        assertTrue(m.reason().startsWith("Tech 73% by AI/Tech look-through; rest unplaced — "), m.reason());
        assertTrue(m.reason().contains("cover 6% of it (needs 25%)"), m.reason());

        ClassMapper.Mapping china = mapper.defaultFor(fund("MCTS", 0, 0, Map.of()));
        assertFalse(china.resolved());
        assertTrue(china.reason().startsWith("no country mix"), china.reason());
    }

    @Test
    void aStockWithNoCountryIsPlacedByAPoundListingOrLeftUnmapped() {
        ClassMapper.Mapping hicl = mapper.defaultFor(stock("HICL", 0, null, "GBp"));
        assertEquals(Map.of(OutlookClass.UK_EQUITIES, 1.0), hicl.weights());
        assertTrue(hicl.reason().startsWith("London listing"), hicl.reason());

        assertFalse(mapper.defaultFor(stock("XYZ", 0, null, "USD")).resolved());
        assertFalse(mapper.defaultFor(stock("XYZ", 0, "  ", null)).resolved());
        ClassMapper.Mapping unfetched = mapper.defaultFor(
                new ClassMapper.Facts("NEW", false, 0, 0, 0, null, null, null, false));
        assertFalse(unfetched.resolved());
        assertTrue(unfetched.reason().contains("no fundamentals fetched yet"), unfetched.reason());

        ClassMapper.Mapping jersey = mapper.defaultFor(stock("GLEN", 0, "Jersey", "GBp"));
        assertFalse(jersey.resolved(), "a country on neither list surfaces by name");
        assertTrue(jersey.reason().contains("Jersey"));
    }

    @Test
    void roundingCrumbsAreNotExposure() {
        // An all-semiconductor fund arrives at 99.97% Tech; the 0.03% is the look-through's penny.
        ClassMapper.Mapping semi = mapper.defaultFor(fund("SEMI", 0.9997, 0,
                Map.of("United States", 0.41, "Taiwan", 0.08)));
        assertEquals(Map.of(OutlookClass.TECH, 1.0), semi.weights());
        assertEquals("Tech 100% by AI/Tech look-through", semi.reason());
        ClassMapper.Mapping almostNone = mapper.defaultFor(fund("XWIS", 0.003, 0,
                Map.of("United States", 0.3)));
        assertEquals(Map.of(OutlookClass.US_EQUAL_WEIGHT, 1.0), almostNone.weights());
        assertFalse(almostNone.reason().startsWith("Tech"), almostNone.reason());
    }

    @Test
    void aTechShareOutsideZeroToOneIsClamped() {
        assertEquals(Map.of(OutlookClass.TECH, 1.0),
                mapper.defaultFor(stock("NVDA", 1.0000001, "United States", "USD")).weights());
        assertEquals(Map.of(OutlookClass.US_EQUAL_WEIGHT, 1.0),
                mapper.defaultFor(stock("V", Double.NaN, "United States", "USD")).weights());
    }

    @Test
    void regionsAndSterlingAreRecognisedLoosely() {
        assertEquals(ClassMapper.Region.US, ClassMapper.regionOf(" United States "));
        assertEquals(ClassMapper.Region.UK, ClassMapper.regionOf("UK"));
        assertEquals(ClassMapper.Region.EMERGING, ClassMapper.regionOf("South Korea"));
        assertEquals(ClassMapper.Region.DEVELOPED, ClassMapper.regionOf("Japan"));
        assertNull(ClassMapper.regionOf(null));
        assertTrue(ClassMapper.isSterling("GBp") && ClassMapper.isSterling("GBP") && ClassMapper.isSterling("gbx"));
        assertFalse(ClassMapper.isSterling("USD") || ClassMapper.isSterling(null));
        assertEquals("46%", ClassMapper.pct(0.4632));
    }

    @Test
    void aMappingWithNoWeightsIsUnresolved() {
        assertFalse(new ClassMapper.Mapping(null, "x").resolved());
        assertTrue(new ClassMapper.Mapping(Map.of(OutlookClass.GOLD, 1.0), "x").resolved());
    }
}
