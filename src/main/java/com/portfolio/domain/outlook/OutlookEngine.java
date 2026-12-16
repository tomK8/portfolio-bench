package com.portfolio.domain.outlook;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

/**
 * The Monte Carlo behind the Outlook tab: yearly steps, buy and hold, every book on the same
 * scenarios.
 *
 * <p><b>The same inputs always give the same numbers.</b> The seed is fixed, and each scenario
 * pair draws from its own stream, seeded from the seed and the pair's index alone. So the result
 * does not depend on how many threads ran it, on what order they finished in, on the book, or on
 * the assumption set — the shocks are standardised and a set only scales them. That last point is
 * what lets a what-if, and later two assumption sets side by side, be compared on identical
 * scenarios: a difference between two books is the change, not sampling noise.
 *
 * <p><b>Scenarios come in mirrored pairs</b> (antithetic variates): the second of each pair takes
 * the first's shocks with the sign flipped. For a single class the simulated log outcomes are then
 * exactly symmetric about {@code T·ln(1 + r)}, so its median is {@code (1 + r)^T} to within the
 * gap between the two middle scenarios — not merely close on average — and every statistic is
 * less noisy for the same work.
 *
 * <p><b>Horizons may be fractional.</b> A 9.5-year run is nine whole years and a half-year step
 * whose drift is halved and whose shock is scaled by {@code √0.5}, so variance stays additive in
 * time. Matured bonds and cash are exact, not stepped.
 */
public final class OutlookEngine {

    /** Scenarios per run: 100,000 mirrored pairs. */
    public static final int SCENARIOS = 200_000;

    /** Fixed so a run is repeatable; changing it changes every published number by noise only. */
    public static final long SEED = 20_261_216L;

    /** A run compares at most this many books (current + changed today; phase 2 may add sets). */
    public static final int MAX_BOOKS = 4;

    private final int pairs;
    private final long seed;

    public OutlookEngine() {
        this(SCENARIOS, SEED);
    }

    /** Visible for tests: fewer scenarios, or another seed to measure noise. */
    public OutlookEngine(int scenarios, long seed) {
        if (scenarios < 2 || scenarios % 2 != 0) {
            throw new IllegalArgumentException("Scenarios come in pairs: need an even number ≥ 2");
        }
        this.pairs = scenarios / 2;
        this.seed = seed;
    }

    public int scenarios() {
        return pairs * 2;
    }

    /**
     * Simulates every book on the same scenarios and summarises each at the horizon.
     *
     * @return one outcome per book, in the order given
     */
    public List<Outcome> run(Settings settings, List<Book> books) {
        if (books == null || books.isEmpty()) return List.of();
        if (books.size() > MAX_BOOKS) {
            throw new IllegalArgumentException("At most " + MAX_BOOKS + " books per run");
        }
        int nBooks = books.size();
        int k = OutlookClass.MARKET_COUNT;
        double horizon = settings.horizonYears();
        int full = (int) Math.floor(horizon + 1e-9);
        double frac = horizon - full;
        if (frac < 1e-9) frac = 0;
        int steps = full + (frac > 0 ? 1 : 0);

        double[] times = new double[steps];
        double[] lengths = new double[steps];
        for (int j = 0; j < steps; j++) {
            boolean whole = j < full;
            times[j] = whole ? j + 1 : horizon;
            lengths[j] = whole ? 1 : frac;
        }

        double[] mu = new double[k];
        double[] sigma = new double[k];
        for (OutlookClass c : OutlookClass.MARKET) {
            mu[c.index()] = Math.log1p(settings.set().returnOf(c));
            sigma[c.index()] = settings.set().volOf(c);
        }

        double[][] exposure = new double[nBooks][];
        double[][] riskFree = new double[nBooks][steps];
        for (int b = 0; b < nBooks; b++) {
            exposure[b] = books.get(b).marketGbp();
            for (int j = 0; j < steps; j++) {
                riskFree[b][j] = books.get(b).riskFreeValueAt(times[j], settings.cashRate());
            }
        }

        int n = pairs * 2;
        float[][][] fan = new float[nBooks][steps][n];
        double[][] last = new double[nBooks][n];
        final int stepCount = steps;

        IntStream.range(0, pairs).parallel().forEach(i -> {
            SplittableRandom rng = new SplittableRandom(mix(seed, i));
            double[] z = new double[k];
            double[] x = new double[k];
            double[] up = new double[k];
            double[] down = new double[k];
            double[] growUp = new double[k];
            double[] growDown = new double[k];
            for (int j = 0; j < stepCount; j++) {
                Shocks.draw(rng, z, x);
                double len = lengths[j];
                double root = Math.sqrt(len);
                for (int c = 0; c < k; c++) {
                    double drift = mu[c] * len;
                    double shock = sigma[c] * root * x[c];
                    up[c] += drift + shock;
                    down[c] += drift - shock;
                    growUp[c] = Math.exp(up[c]);
                    growDown[c] = Math.exp(down[c]);
                }
                for (int b = 0; b < nBooks; b++) {
                    double vu = riskFree[b][j];
                    double vd = vu;
                    double[] e = exposure[b];
                    for (int c = 0; c < k; c++) {
                        if (e[c] == 0) continue;
                        vu += e[c] * growUp[c];
                        vd += e[c] * growDown[c];
                    }
                    fan[b][j][2 * i] = (float) vu;
                    fan[b][j][2 * i + 1] = (float) vd;
                    if (j == stepCount - 1) {
                        last[b][2 * i] = vu;
                        last[b][2 * i + 1] = vd;
                    }
                }
            }
        });

        // Each (book, step) column is sorted on its own — independent, so parallel and still
        // deterministic.
        IntStream.range(0, nBooks * steps).parallel()
                .forEach(idx -> Arrays.sort(fan[idx / stepCount][idx % stepCount]));

        List<Outcome> out = new ArrayList<>(nBooks);
        for (int b = 0; b < nBooks; b++) {
            out.add(summarise(books.get(b), last[b], fan[b], times, settings));
        }
        return out;
    }

    private static Outcome summarise(Book book, double[] finals, float[][] sortedFan, double[] times,
                                     Settings settings) {
        double start = book.totalGbp();
        double[] w = finals.clone();
        Arrays.sort(w);
        int n = w.length;

        double sum = 0;
        double sumLog = 0;
        double sumInverse = 0;
        boolean positive = w[0] > 0;
        for (double v : w) {
            sum += v;
            if (positive) {
                sumLog += Math.log(v);
                sumInverse += 1 / v;
            }
        }
        Double pureGrowth = positive ? Math.exp(sumLog / n) : null;
        Double moderateRisk = positive ? n / sumInverse : null;

        double hurdle = start * Math.pow(1 + settings.hurdle(), settings.horizonYears());
        int below = countBelow(w, hurdle);

        Outcome.Stats nominal = new Outcome.Stats(quantile(w, 0.5), sum / n, quantile(w, 0.1),
                quantile(w, 0.9), pureGrowth, moderateRisk);
        double deflator = settings.deflator();

        List<Outcome.FanPoint> fan = new ArrayList<>(times.length + 1);
        fan.add(new Outcome.FanPoint(0, 1, start, start, start));
        for (int j = 0; j < times.length; j++) {
            float[] col = sortedFan[j];
            fan.add(new Outcome.FanPoint(times[j], settings.deflatorAt(times[j]),
                    quantile(col, 0.1), quantile(col, 0.5), quantile(col, 0.9)));
        }
        return new Outcome(start, hurdle, (double) below / n, deflator, nominal,
                nominal.divide(deflator), List.copyOf(fan));
    }

    /** Linear interpolation between order statistics at {@code (n − 1)·p}. */
    static double quantile(double[] sorted, double p) {
        double h = (sorted.length - 1) * p;
        int lo = (int) Math.floor(h);
        int hi = Math.min(lo + 1, sorted.length - 1);
        return sorted[lo] + (h - lo) * (sorted[hi] - sorted[lo]);
    }

    static double quantile(float[] sorted, double p) {
        double h = (sorted.length - 1) * p;
        int lo = (int) Math.floor(h);
        int hi = Math.min(lo + 1, sorted.length - 1);
        return sorted[lo] + (h - lo) * ((double) sorted[hi] - sorted[lo]);
    }

    /** How many of {@code sorted} are strictly below {@code threshold}. */
    static int countBelow(double[] sorted, double threshold) {
        int lo = 0;
        int hi = sorted.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (sorted[mid] < threshold) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    /** SplitMix64's finaliser over {@code seed} and the pair index: one independent stream each. */
    static long mix(long seed, long index) {
        long z = seed + 0x9E3779B97F4A7C15L * (index + 1);
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
