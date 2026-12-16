package com.portfolio.application;

import com.portfolio.adapter.YahooTickerMap;
import com.portfolio.domain.SectorClassifier;
import com.portfolio.domain.model.Account;
import com.portfolio.domain.model.CashTransaction;
import com.portfolio.domain.model.PriceBar;
import com.portfolio.domain.model.QuoteSummary;
import com.portfolio.domain.model.TransactionType;
import com.portfolio.domain.outlook.OutlookClass;
import com.portfolio.domain.outlook.OutlookEngine;
import com.portfolio.persistence.CashTransactionRepository;
import com.portfolio.persistence.FundamentalsRepository;
import com.portfolio.persistence.JdbcConnectionFactory;
import com.portfolio.persistence.KeyValueStore;
import com.portfolio.persistence.OutlookMappingRepository;
import com.portfolio.persistence.PriceHistoryRepository;
import com.portfolio.port.HistoricalFxRateProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The service end to end on a small synthetic book: a fund that is 60% Tech with US-named
 * holdings, a UK bank, a fund nothing can place, a gilt HL prices, a holding with no price, and
 * cash. The engine is shrunk to 2,000 scenarios — the statistics are the engine's tests; these
 * are about what goes into it and what comes back.
 */
class OutlookServiceTest {

    private static final HistoricalFxRateProvider NO_FX = (ccy, from, to) -> new TreeMap<>();
    private static final Clock TODAY = Clock.fixed(Instant.parse("2026-12-16T12:00:00Z"), ZoneId.of("Europe/London"));
    private static final String GILT = "GILT 4.75% 2038";

    @TempDir
    Path dbDir;

    private OutlookService service() {
        JdbcConnectionFactory cf = new JdbcConnectionFactory(dbDir);
        KeyValueStore kv = new KeyValueStore(dbDir);
        AllocationService alloc = new AllocationService(new CashTransactionRepository(cf, kv),
                new PriceHistoryRepository(cf), NO_FX, new YahooTickerMap(), kv);
        return new OutlookService(alloc, new FundamentalsRepository(cf), new SectorClassifier(),
                new OutlookMappingRepository(cf), kv, ShareClassRegistry.NONE,
                new FundamentalsWarmer(symbols -> { }), new OutlookEngine(2_000, OutlookEngine.SEED), TODAY);
    }

    private void seed(boolean withGiltYields) {
        JdbcConnectionFactory cf = new JdbcConnectionFactory(dbDir);
        KeyValueStore kv = new KeyValueStore(dbDir);
        new CashTransactionRepository(cf, kv).saveII(List.of(
                contribution("2024-01-01", 300_000),
                trade("2024-01-02", "FUND", 1_000, -100_000),
                trade("2024-01-02", "UKCO", 1_000, -50_000),
                trade("2024-01-02", "MYSTERY", 100, -10_000),
                trade("2024-01-02", GILT, 50_000, -50_000),
                trade("2024-01-02", "NOPRICE", 10, -1_000)));
        new PriceHistoryRepository(cf).savePriceBars(List.of(
                bar("FUND", "100"), bar("UKCO", "50"), bar("MYSTERY", "100"), bar(GILT, "95.24")));

        FundamentalsRepository f = new FundamentalsRepository(cf);
        Instant now = Instant.now();
        f.save("FUND", fund("FUND", Map.of("technology", "0.6", "healthcare", "0.1", "financial_services", "0.3"),
                List.of(new QuoteSummary.FundHolding("AAA", "Aaa Inc", new BigDecimal("0.3")),
                        new QuoteSummary.FundHolding("BBB", "Bbb Inc", new BigDecimal("0.1")))), now);
        f.save("AAA", stock("AAA", "Technology", "United States", "USD"), now);
        f.save("BBB", stock("BBB", "Healthcare", "United States", "USD"), now);
        f.save("UKCO", stock("UKCO", "Financial Services", "United Kingdom", "GBp"), now);
        f.save("MYSTERY", fund("MYSTERY", Map.of("industrials", "1.0"), List.of()), now);

        Map<String, String> refs = new LinkedHashMap<>();
        refs.put(GILT, "GB00B00NY175|B00NY17|2038-12-07");
        refs.put("GILT 4.25% 2034", "GB00X|X|2034-06-07");
        refs.put("GILT 1% 2024", "GB00Y|Y|2024-07-22");
        kv.putStringMap(GiltPriceFetchJob.REF_MAP_KEY, refs);
        if (withGiltYields) {
            Map<String, String> yields = new LinkedHashMap<>();
            yields.put(GILT, "4.6");
            yields.put("GILT 4.25% 2034", "4.5");
            yields.put("GILT 1% 2024", "4.0");
            kv.putStringMap(GiltPriceFetchJob.YIELD_MAP_KEY, yields);
        }
    }

    private static OutlookService.RunRequest move(String from, String to, double amount) {
        return new OutlookService.RunRequest(null, null, null, null, null, from, to, amount, null, null);
    }

    private static OutlookService.HoldingRow row(OutlookService.OutlookReport r, String id) {
        return r.holdings().stream().filter(h -> h.id().equals(id)).findFirst().orElseThrow();
    }

    private static Map<String, OutlookService.ExposureRow> exposures(OutlookService.OutlookReport r) {
        Map<String, OutlookService.ExposureRow> m = new LinkedHashMap<>();
        r.exposures().forEach(e -> m.put(e.key(), e));
        return m;
    }

    @Test
    void theBookIsMappedByTheDefaultRulesAndWhatCannotBeIsNamed() {
        seed(true);
        OutlookService.OutlookReport r = service().report(OutlookService.RunRequest.defaults());
        assertNull(r.error());

        OutlookService.HoldingRow fund = row(r, "FUND");
        assertEquals("DEFAULT", fund.kind());
        assertEquals(0.6, fund.weights().get(OutlookClass.TECH), 1e-9);
        assertEquals(0.4, fund.weights().get(OutlookClass.US_EQUAL_WEIGHT), 1e-9,
                "the rest goes by its named holdings' country, healthcare slice included");
        assertEquals(Map.of(OutlookClass.UK_EQUITIES, 1.0), row(r, "UKCO").weights());
        assertEquals("UNMAPPED", row(r, "MYSTERY").kind());

        OutlookService.HoldingRow gilt = row(r, GILT);
        assertEquals("BOND", gilt.kind());
        assertEquals(4.6, gilt.yieldPct(), 1e-12);
        assertEquals("2038-12-07", gilt.maturity());
        assertTrue(gilt.reason().contains("7 Dec 2038"), gilt.reason());
        assertEquals("CASH", row(r, "cash:II|GBP").kind());

        assertEquals(2, r.excluded().size());
        assertEquals("MYSTERY", r.excluded().get(0).label());
        assertTrue(r.excluded().get(0).reason().startsWith("Not mapped to a class — "));
        assertEquals("NOPRICE", r.excluded().get(1).label());
        assertNull(r.excluded().get(1).gbp(), "it could not be valued, so there is no figure to show");

        double simulated = 100_000 + 50_000 + 47_620 + 89_000;
        assertEquals(simulated, r.simulatedGbp(), 0.01);
        assertEquals(50_000, r.singleStockGbp(), 0.01);
        assertNotNull(r.current());
        assertEquals(simulated, r.current().startGbp(), 0.01);
        assertNull(r.changed());
        assertNull(r.move());

        Map<String, OutlookService.ExposureRow> e = exposures(r);
        assertEquals(60_000, e.get("TECH").currentGbp(), 0.01);
        assertEquals(40_000, e.get("US_EQUAL_WEIGHT").currentGbp(), 0.01);
        assertEquals(89_000, e.get("CASH").currentGbp(), 0.01);
        assertEquals(47_620, e.get("BONDS_HELD").currentGbp(), 0.01);
        assertNull(e.get("GOLD"), "an empty class is not a row");
        assertNull(e.get("TECH").changedGbp());

        assertEquals("consensus", r.settings().setId());
        assertEquals(2_000, r.settings().scenarios());
        assertEquals(3, r.sets().size());
        assertEquals(11, r.classes().size());
        assertEquals(List.of("GILT 4.25% 2034", GILT), r.gilts().stream().map(OutlookService.GiltOption::symbol).toList(),
                "soonest first, and a matured gilt is not offered");
    }

    @Test
    void aMoveFromAClassRunsOnTheSameScenariosAsTheBookAsItStands() {
        seed(true);
        OutlookService s = service();
        OutlookService.OutlookReport before = s.report(OutlookService.RunRequest.defaults());
        OutlookService.OutlookReport r = s.report(move("class:TECH", "class:CASH", 30_000));
        assertNull(r.error());
        assertEquals(before.current(), r.current(), "the book as it stands is unchanged by being compared");
        assertNotNull(r.changed());
        assertEquals(r.current().startGbp(), r.changed().startGbp(), 0.01, "a move neither creates nor destroys value");
        assertEquals("Move £30,000 from Tech to Cash", r.move().description());
        assertEquals(1, r.move().sales().size());
        assertEquals("FUND", r.move().sales().get(0).id());

        Map<String, OutlookService.ExposureRow> e = exposures(r);
        assertEquals(42_000, e.get("TECH").changedGbp(), 0.01, "the fund is sold whole-pro-rata");
        assertEquals(28_000, e.get("US_EQUAL_WEIGHT").changedGbp(), 0.01);
        assertEquals(119_000, e.get("CASH").changedGbp(), 0.01);
    }

    @Test
    void aGiltHlPricesCanBeTheDestinationAtItsPublishedYield() {
        seed(true);
        OutlookService.OutlookReport r = service().report(move("holding:UKCO", "gilt:GILT 4.25% 2034", 20_000));
        assertNull(r.error());
        assertEquals("Move £20,000 from UKCO to GILT 4.25% 2034 at 4.5% to 7 Jun 2034", r.move().description());
        assertEquals(67_620, exposures(r).get("BONDS_HELD").changedGbp(), 0.01);
    }

    @Test
    void aTypedBondMaturesAtTheHorizonUnlessGivenADate() {
        seed(true);
        OutlookService s = service();
        OutlookService.OutlookReport r = s.report(new OutlookService.RunRequest(null, 9.5, null, null, null,
                "class:CASH", "bond", 10_000.0, 5.15, null));
        assertNull(r.error());
        assertEquals("Move £10,000 from Cash to Bond at 5.15% to 16 Jun 2036", r.move().description());
        OutlookService.OutlookReport dated = s.report(new OutlookService.RunRequest(null, null, null, null, null,
                "class:CASH", "bond", 10_000.0, 4.0, LocalDate.of(2030, 1, 1)));
        assertEquals("Move £10,000 from Cash to Bond at 4% to 1 Jan 2030", dated.move().description());
    }

    @Test
    void badSettingsAndImpossibleMovesComeBackAsAMessage() {
        seed(true);
        OutlookService s = service();

        OutlookService.OutlookReport longHorizon = s.report(new OutlookService.RunRequest(null, 40.0,
                null, null, null, null, null, null, null, null));
        assertTrue(longHorizon.error().startsWith("Horizon must be"), longHorizon.error());
        assertNull(longHorizon.current());
        assertTrue(longHorizon.holdings().size() > 0, "the mapping table still renders");

        assertEquals("Unknown assumption set: bull", s.report(new OutlookService.RunRequest("bull",
                null, null, null, null, null, null, null, null, null)).error());

        OutlookService.OutlookReport tooMuch = s.report(move("holding:UKCO", "class:CASH", 60_000));
        assertEquals("£60,000 is more than the £50,000 held in UKCO", tooMuch.error());
        assertNotNull(tooMuch.current(), "the book as it stands still runs");
        assertNull(tooMuch.changed());

        assertEquals("Choose where the money goes",
                s.report(move("class:TECH", null, 1)).error());
        assertEquals("Choose where the money comes from",
                s.report(move(null, "class:CASH", 1)).error());
        assertEquals("Enter an amount to move", s.report(new OutlookService.RunRequest(null, null, null, null,
                null, "class:TECH", "class:CASH", null, null, null)).error());
        assertEquals("Unrecognised source: TECH", s.report(move("TECH", "class:CASH", 1)).error());
        assertEquals("Unrecognised destination: cash", s.report(move("class:TECH", "cash", 1)).error());
        assertEquals("Unknown class: BONDS", s.report(move("class:BONDS", "class:CASH", 1)).error());
        assertEquals("HL publishes no yield and maturity for GILT 9% 2099",
                s.report(move("class:TECH", "gilt:GILT 9% 2099", 1)).error());
        assertEquals("GILT 1% 2024 has already matured",
                s.report(move("class:TECH", "gilt:GILT 1% 2024", 1)).error());
        assertEquals("Enter the bond's yield", s.report(move("class:TECH", "bond", 1)).error());
        assertEquals("The bond's maturity must be after today", s.report(new OutlookService.RunRequest(null, null,
                null, null, null, "class:TECH", "bond", 1.0, 5.0, LocalDate.of(2026, 1, 1))).error());
    }

    @Test
    void anOverrideReplacesTheDefaultUntilItIsReset() {
        seed(true);
        OutlookService s = service();
        s.saveMapping("MYSTERY", Map.of("DEVELOPED_EX_US", 70.0, "us_equal_weight", 30.0, "GOLD", 0.0));
        OutlookService.OutlookReport r = s.report(OutlookService.RunRequest.defaults());
        OutlookService.HoldingRow m = row(r, "MYSTERY");
        assertEquals("OVERRIDE", m.kind());
        assertEquals(0.7, m.weights().get(OutlookClass.DEVELOPED_EX_US), 1e-9);
        assertEquals(0.3, m.weights().get(OutlookClass.US_EQUAL_WEIGHT), 1e-9);
        assertEquals("Your mapping", m.reason());
        assertTrue(m.defaultWeights().isEmpty());
        assertEquals(1, r.excluded().size(), "only the unpriced holding is left out now");
        assertEquals(7_000, exposures(r).get("DEVELOPED_EX_US").currentGbp(), 0.01);

        // Shares that add up to 99.8 are accepted and normalised.
        s.saveMapping("UKCO", Map.of("UK_EQUITIES", 99.8));
        assertEquals(1.0, row(s.report(OutlookService.RunRequest.defaults()), "UKCO").weights()
                .get(OutlookClass.UK_EQUITIES), 1e-12);

        s.resetMapping("MYSTERY");
        assertEquals("UNMAPPED", row(s.report(OutlookService.RunRequest.defaults()), "MYSTERY").kind());
    }

    @Test
    void anOverrideIsValidatedBeforeItIsStored() {
        seed(true);
        OutlookService s = service();
        assertEquals("The shares must add up to 100% (they add up to 90%)", assertThrows(
                IllegalArgumentException.class, () -> s.saveMapping("UKCO", Map.of("TECH", 90.0))).getMessage());
        assertThrows(IllegalArgumentException.class, () -> s.saveMapping(GILT, Map.of("GILT_FUND", 100.0)));
        assertThrows(IllegalArgumentException.class, () -> s.saveMapping("cash:II|GBP", Map.of("TECH", 100.0)));
        assertThrows(IllegalArgumentException.class, () -> s.saveMapping("UKCO", Map.of("BONDS", 100.0)));
        assertThrows(IllegalArgumentException.class, () -> s.saveMapping("UKCO", Map.of("TECH", -10.0, "GOLD", 110.0)));
        assertThrows(IllegalArgumentException.class, () -> s.saveMapping(" ", Map.of("TECH", 100.0)));
        assertThrows(IllegalArgumentException.class, () -> s.saveMapping("UKCO", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> s.resetMapping(null));
    }

    @Test
    void aGiltWithNoPublishedYieldIsLeftOutAndNamed() {
        seed(false);
        OutlookService.OutlookReport r = service().report(OutlookService.RunRequest.defaults());
        OutlookService.HoldingRow gilt = row(r, GILT);
        assertEquals("BOND_NO_YIELD", gilt.kind());
        assertTrue(r.excluded().stream().anyMatch(x -> x.label().equals(GILT)
                && x.reason().contains("no redemption yield")));
        assertTrue(r.gilts().isEmpty(), "nothing to offer as a destination without yields");
    }

    @Test
    void theSettingsUsedAreEchoed() {
        seed(true);
        OutlookService.OutlookReport r = service().report(new OutlookService.RunRequest("valuation-bear",
                9.5, 3.5, 2.5, 4.5, null, null, null, null, null));
        assertNull(r.error());
        OutlookService.SettingsView v = r.settings();
        assertEquals("Valuation-bear", v.setLabel());
        assertEquals(9.5, v.horizonYears());
        assertEquals(3.5, v.cashRatePct(), 1e-12);
        assertEquals(2.5, v.inflationPct(), 1e-12);
        assertEquals(4.5, v.hurdlePct(), 1e-12);
        assertEquals(5, v.tailDof());
        assertEquals(8.0, v.tailCapSd());
        assertEquals(9.5, r.current().fan().get(r.current().fan().size() - 1).years());
    }

    @Test
    void anEmptyLedgerIsAWarningNotAnError() {
        OutlookService.OutlookReport r = service().report(null);
        assertNull(r.error());
        assertNull(r.current());
        assertTrue(r.warnings().get(0).startsWith("No cash-ledger transactions yet"));
        assertTrue(r.warnings().get(1).startsWith("Nothing to simulate"));
        assertTrue(r.holdings().isEmpty());
    }

    @Test
    void yearsBetweenDatesUseTheJulianYear() {
        assertEquals(1.0, OutlookService.yearsBetween(LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1)), 0.001);
    }

    // ---- fixtures -------------------------------------------------------------------------------

    private static CashTransaction trade(String date, String symbol, double qty, double amountGbp) {
        return new CashTransaction(date, Account.II, TransactionType.TRANSACTION, symbol,
                qty, amountGbp, "GBP", 1.0, amountGbp, null, null, date);
    }

    private static CashTransaction contribution(String date, double amountGbp) {
        return new CashTransaction(date, Account.II, TransactionType.CONTRIBUTION, "GBP",
                0.0, amountGbp, "GBP", 1.0, amountGbp, null, null, date);
    }

    private static PriceBar bar(String symbol, String close) {
        double c = Double.parseDouble(close);
        return new PriceBar(symbol, LocalDate.now().minusDays(1), null, null, null,
                c, c, 1.0, null, "GBP");
    }

    private static QuoteSummary stock(String symbol, String sector, String country, String ccy) {
        return new QuoteSummary(symbol, ccy, null, null, null, null, null, null, null, null, null,
                Map.of(), Map.of("sector", sector, "country", country), false);
    }

    private static QuoteSummary fund(String symbol, Map<String, String> weights, List<QuoteSummary.FundHolding> top) {
        Map<String, BigDecimal> w = new LinkedHashMap<>();
        weights.forEach((k, v) -> w.put(k, new BigDecimal(v)));
        return new QuoteSummary(symbol, "GBp", null, null, null, null, null, null, null, null, null,
                Map.of(), Map.of(), w, top, false);
    }
}
