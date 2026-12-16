package com.portfolio.domain.outlook;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The four sanity checks the simulator was specified against, plus the properties the design
 * leans on: repeatability, mirrored pairs, common scenarios across books, fractional horizons.
 */
class OutlookEngineTest {

    private static final OutlookEngine ENGINE = new OutlookEngine();

    private static Settings settings(double years) {
        return new Settings(AssumptionSet.CONSENSUS, years, 0.04, 0.03, 0.05);
    }

    private static Book only(OutlookClass c, double gbp) {
        return Book.of(Map.of(c, gbp), List.of());
    }

    private static Outcome one(Settings s, Book b) {
        return ENGINE.run(s, List.of(b)).get(0);
    }

    // ---- the user's sanity checks ----------------------------------------------------------

    @Test
    void aBondHeldToMaturityIsTheSameInEveryScenario() {
        // £100k at 5.15% for 9.5 years: about £161k, with no spread at all.
        Book b = new Book(new double[OutlookClass.MARKET_COUNT], 0,
                List.of(new Book.Bond("gilt", 100_000, 0.0515, 9.5)));
        Outcome o = one(settings(9.5), b);
        double expected = 100_000 * Math.pow(1.0515, 9.5);
        assertEquals(161_100, expected, 100);
        assertEquals(expected, o.nominal().p10(), 1e-3);
        assertEquals(expected, o.nominal().median(), 1e-3);
        assertEquals(expected, o.nominal().p90(), 1e-3);
        assertEquals(expected, o.nominal().pureGrowth(), 1e-3);
        assertEquals(expected, o.nominal().moderateRisk(), 1e-3);
    }

    @Test
    void cashGrowsAtTheCashRate() {
        Outcome o = one(settings(9.5), only(OutlookClass.CASH, 100_000));
        assertEquals(145_100, o.nominal().median(), 100);
        assertEquals(o.nominal().p10(), o.nominal().p90(), 1e-6);
    }

    @Test
    void ukEquitiesMatchTheSpecifiedMedianAndBadCase() {
        // Consensus 6.75%, 14% vol, 9.5 years: median ≈ £186k, worst 1-in-10 roughly £105–110k.
        Outcome o = one(settings(9.5), only(OutlookClass.UK_EQUITIES, 100_000));
        assertEquals(100_000 * Math.pow(1.0675, 9.5), o.nominal().median(), 50);
        assertTrue(o.nominal().p10() > 105_000 && o.nominal().p10() < 110_000,
                "worst 1-in-10 was " + o.nominal().p10());
    }

    @Test
    void everyClassHasItsMedianAtCompoundGrowth() {
        // Mirrored pairs make the simulated log outcomes exactly symmetric about T·ln(1+r).
        for (OutlookClass c : OutlookClass.MARKET) {
            Outcome o = one(settings(10), only(c, 1.0));
            double expected = Math.pow(1 + AssumptionSet.CONSENSUS.returnOf(c), 10);
            assertEquals(expected, o.nominal().median(), expected * 1e-4, c.label());
            // ...and for a single class the pure-growth score is the median too: E[ln W] = T·ln(1+r).
            assertEquals(expected, o.nominal().pureGrowth(), expected * 1e-9, c.label());
        }
    }

    // ---- repeatability and noise ---------------------------------------------------------------

    @Test
    void theSameInputsGiveTheSameNumbers() {
        Book b = mixedBook();
        Outcome a = one(settings(10), b);
        Outcome c = one(settings(10), b);
        assertEquals(a, c);
    }

    @Test
    void anotherSeedMovesTheHeadlineNumbersByWellUnderAPercent() {
        Book b = mixedBook();
        Outcome a = new OutlookEngine(OutlookEngine.SCENARIOS, 1).run(settings(10), List.of(b)).get(0);
        Outcome c = new OutlookEngine(OutlookEngine.SCENARIOS, 2).run(settings(10), List.of(b)).get(0);
        assertClose(a.nominal().median(), c.nominal().median(), 0.005);
        assertClose(a.nominal().mean(), c.nominal().mean(), 0.005);
        assertClose(a.nominal().p10(), c.nominal().p10(), 0.005);
        assertClose(a.nominal().p90(), c.nominal().p90(), 0.005);
        assertClose(a.nominal().pureGrowth(), c.nominal().pureGrowth(), 0.005);
        assertClose(a.nominal().moderateRisk(), c.nominal().moderateRisk(), 0.005);
    }

    @Test
    void pureTechsAverageSettlesBecauseTheTailsAreCapped() {
        // Uncapped t(5) log returns have no finite mean; this was ±5% between seeds at 200k.
        Book b = only(OutlookClass.TECH, 1.0);
        double m1 = new OutlookEngine(OutlookEngine.SCENARIOS, 11).run(settings(10), List.of(b)).get(0).nominal().mean();
        double m2 = new OutlookEngine(OutlookEngine.SCENARIOS, 12).run(settings(10), List.of(b)).get(0).nominal().mean();
        assertClose(m1, m2, 0.01);
    }

    @Test
    void booksInOneRunShareTheirScenarios() {
        // The same book twice in one run is the same outcome twice — the comparison is noise-free.
        Book b = mixedBook();
        List<Outcome> both = ENGINE.run(settings(10), List.of(b, b));
        assertEquals(both.get(0), both.get(1));
        // And a book's outcome does not depend on what it is compared with.
        Outcome alone = one(settings(10), b);
        Outcome paired = ENGINE.run(settings(10), List.of(only(OutlookClass.GOLD, 5), b)).get(1);
        assertEquals(alone, paired);
    }

    @Test
    void movingTechToCashLowersTheMedianAndRaisesTheBadCase() {
        Book before = mixedBook();
        double[] m = before.marketGbp();
        m[OutlookClass.TECH.index()] -= 50_000;
        Book after = new Book(m, before.cashGbp() + 50_000, before.bonds());
        List<Outcome> o = ENGINE.run(settings(10), List.of(before, after));
        assertEquals(o.get(0).startGbp(), o.get(1).startGbp(), 1e-6);
        assertTrue(o.get(1).nominal().median() < o.get(0).nominal().median());
        assertTrue(o.get(1).nominal().p10() > o.get(0).nominal().p10());
        assertTrue(o.get(1).nominal().mean() < o.get(0).nominal().mean());
    }

    // ---- shape of the result -------------------------------------------------------------------

    @Test
    void aPartYearHorizonEndsOnThePartYear() {
        Outcome o = one(settings(9.5), mixedBook());
        List<Outcome.FanPoint> fan = o.fan();
        assertEquals(11, fan.size(), "today, nine whole years and the half");
        assertEquals(0, fan.get(0).years());
        assertEquals(o.startGbp(), fan.get(0).median());
        assertEquals(9.5, fan.get(10).years());
        assertEquals(o.nominal().median(), fan.get(10).median(), o.nominal().median() * 1e-6);
        assertEquals(Math.pow(1.03, 9.5), fan.get(10).deflator(), 1e-12);
        for (int i = 1; i < fan.size(); i++) {
            assertTrue(fan.get(i).p10() <= fan.get(i).median() && fan.get(i).median() <= fan.get(i).p90());
        }
    }

    @Test
    void todaysMoneyIsThePoundFigureDeflated() {
        Outcome o = one(settings(10), mixedBook());
        double d = Math.pow(1.03, 10);
        assertEquals(d, o.deflator(), 1e-12);
        assertEquals(o.nominal().median() / d, o.real().median(), 1e-6);
        assertEquals(o.nominal().mean() / d, o.real().mean(), 1e-6);
        assertEquals(o.nominal().p10() / d, o.real().p10(), 1e-6);
        assertEquals(o.nominal().moderateRisk() / d, o.real().moderateRisk(), 1e-6);
    }

    @Test
    void theHurdleIsTodaysValueGrownAtTheHurdleRate() {
        Settings s = settings(10);
        Outcome cash = one(s, only(OutlookClass.CASH, 1000));
        assertEquals(1000 * Math.pow(1.05, 10), cash.hurdleGbp(), 1e-9);
        assertEquals(1.0, cash.pBelowHurdle(), "4% cash never beats a 5% hurdle");
        Outcome gilt = one(s, new Book(new double[OutlookClass.MARKET_COUNT], 0,
                List.of(new Book.Bond("g", 1000, 0.06, 20))));
        assertEquals(0.0, gilt.pBelowHurdle(), "a sure 6% always beats it");
        Outcome tech = one(s, only(OutlookClass.TECH, 1000));
        assertTrue(tech.pBelowHurdle() > 0.3 && tech.pBelowHurdle() < 0.8, "" + tech.pBelowHurdle());
    }

    @Test
    void theScoresAreAbsentNotZeroWhenAScenarioEndsAtOrBelowZero() {
        // A short (negative exposure) against cash can end underwater; ln W and 1/W stop meaning
        // anything there, so the scores are withheld rather than printed as a number.
        Book shortTech = Book.of(Map.of(OutlookClass.TECH, -100.0, OutlookClass.CASH, 101.0), List.of());
        Outcome o = one(settings(10), shortTech);
        assertNull(o.nominal().pureGrowth());
        assertNull(o.nominal().moderateRisk());
        assertNull(o.real().pureGrowth());
    }

    @Test
    void theRiskAdjustedScoresSitBelowTheAverage() {
        // Not necessarily below the median: with a large risk-free floor, ln W is right-skewed and
        // exp(E[ln W]) lands above the median. The panel's wording says "average" for this reason.
        Outcome o = one(settings(10), mixedBook());
        assertTrue(o.nominal().moderateRisk() < o.nominal().pureGrowth());
        assertTrue(o.nominal().pureGrowth() < o.nominal().mean());
    }

    @Test
    void anEmptyListOfBooksIsAnEmptyResult() {
        assertEquals(List.of(), ENGINE.run(settings(10), List.of()));
        assertEquals(List.of(), ENGINE.run(settings(10), null));
    }

    @Test
    void refusesWhatItCannotRun() {
        assertThrows(IllegalArgumentException.class, () -> new OutlookEngine(3, 1));
        assertThrows(IllegalArgumentException.class, () -> new OutlookEngine(0, 1));
        Book b = only(OutlookClass.CASH, 1);
        assertThrows(IllegalArgumentException.class,
                () -> ENGINE.run(settings(1), List.of(b, b, b, b, b)));
        assertEquals(200_000, ENGINE.scenarios());
    }

    @Test
    void quantilesInterpolateBetweenOrderStatistics() {
        double[] d = {1, 2, 3, 4};
        assertEquals(2.5, OutlookEngine.quantile(d, 0.5));
        assertEquals(1.3, OutlookEngine.quantile(d, 0.1), 1e-12);
        assertEquals(4, OutlookEngine.quantile(d, 1.0));
        float[] f = {1, 2, 3, 4};
        assertEquals(2.5, OutlookEngine.quantile(f, 0.5));
        assertEquals(0, OutlookEngine.countBelow(d, 1));
        assertEquals(2, OutlookEngine.countBelow(d, 2.5));
        assertEquals(4, OutlookEngine.countBelow(d, 9));
    }

    /** Roughly the shape of a real book: some Tech, some of the rest, cash and a gilt. */
    private static Book mixedBook() {
        return Book.of(Map.of(
                        OutlookClass.TECH, 290_000.0,
                        OutlookClass.US_EQUAL_WEIGHT, 70_000.0,
                        OutlookClass.UK_EQUITIES, 77_000.0,
                        OutlookClass.HEALTHCARE, 66_000.0,
                        OutlookClass.REITS, 24_000.0,
                        OutlookClass.DEVELOPED_EX_US, 24_000.0,
                        OutlookClass.GOLD, 4_000.0,
                        OutlookClass.CASH, 163_000.0),
                List.of(new Book.Bond("gilt", 279_000, 0.043, 7)));
    }

    private static void assertClose(double a, double b, double rel) {
        assertTrue(Math.abs(a / b - 1) < rel, a + " vs " + b + " differ by more than " + rel * 100 + "%");
    }
}
