package com.portfolio.domain.outlook;

import java.util.SplittableRandom;

/**
 * One year's standardised shocks for the ten market classes: correlated, fat-tailed, unit
 * variance, and capped.
 *
 * <p><b>Multivariate Student-t with 5 degrees of freedom.</b> Ten independent normals are put
 * through the Cholesky factor of {@link AssumptionSet#CORRELATION}, then the whole vector is scaled
 * by one {@code sqrt(3 / χ²₅)} draw — <em>one</em> per year, shared by every class. That shared
 * factor is what makes a turbulent year turbulent for everything at once, which is how crashes
 * behave; independent t marginals would let Tech crash in a year everything else was calm. The
 * {@code 3} (rather than the textbook {@code ν = 5}) is the {@code (ν − 2)/ν} rescale to unit
 * variance, so the stated volatilities hold. The linear correlation of a multivariate t is its
 * scale matrix's, so the stated correlations hold too.
 *
 * <p><b>Each component is capped at ±{@value #CAP} standard deviations, then rescaled so its
 * variance is still exactly one.</b> Uncapped, a t-distributed log return has no finite
 * {@code E[e^X]}: the average outcome and the moderate-risk score (which averages {@code 1/W})
 * have no true value to converge to, and are set by whichever extreme year the seed happens to
 * draw. Measured before building: with 200,000 scenarios pure Tech's average moved ±5% between
 * seeds, against ±1% at 100,000 — more scenarios made it <em>worse</em>, the signature of a mean
 * that does not exist. Capped, it is ±0.3%, and the median and percentiles are unchanged. Eight sd
 * keeps every annual move on record: UK equities' 1974 (−55%) and 1975 (+136%) are about six sd
 * at a 14% volatility, and the cap still lets that class treble or lose two-thirds in one year.
 */
public final class Shocks {

    /** Degrees of freedom of the multivariate t. */
    public static final int DOF = 5;

    /** Cap on each standardised shock, in standard deviations of the uncapped draw. */
    public static final double CAP = 8.0;

    private static final int K = OutlookClass.MARKET_COUNT;

    /** Lower-triangular Cholesky factor of the correlation matrix. */
    private static final double[][] CHOLESKY = cholesky(AssumptionSet.CORRELATION);

    /** sd of the capped draw — dividing by it restores unit variance. */
    static final double CAPPED_SD = Math.sqrt(cappedVariance(CAP));

    private Shocks() {
    }

    /**
     * Fills {@code out} (length {@link OutlookClass#MARKET_COUNT}) with one year's shocks. Always
     * consumes the same number of draws from {@code rng} — 10 normals then 5 — so a scenario's
     * stream never depends on what it is used for.
     */
    static void draw(SplittableRandom rng, double[] z, double[] out) {
        for (int k = 0; k < K; k++) z[k] = rng.nextGaussian();
        double chi = 0;
        for (int i = 0; i < DOF; i++) {
            double g = rng.nextGaussian();
            chi += g * g;
        }
        double scale = Math.sqrt((DOF - 2) / chi);
        for (int k = 0; k < K; k++) {
            double y = 0;
            double[] row = CHOLESKY[k];
            for (int j = 0; j <= k; j++) y += row[j] * z[j];
            double x = y * scale;
            if (x > CAP) x = CAP;
            else if (x < -CAP) x = -CAP;
            out[k] = x / CAPPED_SD;
        }
    }

    static double[][] cholesky(double[][] a) {
        int n = a.length;
        double[][] l = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j <= i; j++) {
                double s = a[i][j];
                for (int k = 0; k < j; k++) s -= l[i][k] * l[j][k];
                if (i == j) {
                    if (!(s > 0)) throw new IllegalStateException("Correlation matrix is not positive definite");
                    l[i][i] = Math.sqrt(s);
                } else {
                    l[i][j] = s / l[j][j];
                }
            }
        }
        return l;
    }

    /**
     * {@code E[min(X², c²)]} for {@code X} a unit-variance t₅, by Simpson's rule on the t density.
     * Computed rather than written down so the cap can move without a stale constant beside it.
     */
    static double cappedVariance(double cap) {
        // X = T·s with s = sqrt((ν−2)/ν); |X| ≤ cap ⇔ |T| ≤ cap / s.
        double s = Math.sqrt((DOF - 2.0) / DOF);
        double tc = cap / s;
        int n = 20_000;                      // even
        double h = tc / n;
        double inner = 0;                    // ∫₀^tc t² f(t) dt
        double mass = 0;                     // ∫₀^tc f(t) dt
        for (int i = 0; i <= n; i++) {
            double t = i * h;
            double w = (i == 0 || i == n) ? 1 : (i % 2 == 1 ? 4 : 2);
            double f = tDensity(t);
            inner += w * t * t * f;
            mass += w * f;
        }
        inner *= h / 3;
        mass *= h / 3;
        double tail = Math.max(0, 0.5 - mass);   // P(T > tc)
        return 2 * (s * s * inner + cap * cap * tail);
    }

    /** Student-t density with {@link #DOF} degrees of freedom. */
    static double tDensity(double t) {
        // Γ(3) / (√(5π) Γ(5/2)) = 2 / (√(5π) · 3√π/4) = 8 / (3π√5)
        double c = 8.0 / (3.0 * Math.PI * Math.sqrt(5.0));
        double base = 1 + t * t / DOF;
        return c / (base * base * base);
    }
}
