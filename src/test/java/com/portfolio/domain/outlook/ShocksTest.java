package com.portfolio.domain.outlook;

import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShocksTest {

    private static final int K = OutlookClass.MARKET_COUNT;

    @Test
    void theCorrelationMatrixHasACholeskyFactor() {
        double[][] r = AssumptionSet.CORRELATION;
        double[][] l = Shocks.cholesky(r);
        for (int i = 0; i < K; i++) {
            assertEquals(1.0, r[i][i]);
            for (int j = 0; j < K; j++) {
                assertEquals(r[i][j], r[j][i], "symmetric");
                double s = 0;
                for (int k = 0; k < K; k++) s += l[i][k] * l[j][k];
                assertEquals(r[i][j], s, 1e-12, "L·Lᵀ reproduces the matrix");
            }
        }
    }

    @Test
    void aMatrixThatIsNotPositiveDefiniteIsRefused() {
        double[][] bad = {{1, 0.9, -0.9}, {0.9, 1, 0.9}, {-0.9, 0.9, 1}};
        assertThrows(IllegalStateException.class, () -> Shocks.cholesky(bad));
    }

    @Test
    void theTDensityIsADensity() {
        // ∫ f over a wide range ≈ 1, and the uncapped variance of the rescaled t is 1.
        assertEquals(1.0, Shocks.cappedVariance(1e3), 2e-3);
        double capped = Shocks.cappedVariance(Shocks.CAP);
        assertTrue(capped < 1 && capped > 0.98, "capping trims a little variance: " + capped);
        assertEquals(Math.sqrt(capped), Shocks.CAPPED_SD, 1e-15);
    }

    @Test
    void drawsHaveUnitVarianceTheStatedCorrelationsAndAreCapped() {
        int n = 400_000;
        double[] sum = new double[K];
        double[] sumSq = new double[K];
        double[][] cross = new double[K][K];
        double max = 0;
        SplittableRandom rng = new SplittableRandom(7);
        double[] z = new double[K];
        double[] x = new double[K];
        for (int i = 0; i < n; i++) {
            Shocks.draw(rng, z, x);
            for (int a = 0; a < K; a++) {
                sum[a] += x[a];
                sumSq[a] += x[a] * x[a];
                max = Math.max(max, Math.abs(x[a]));
                for (int b = 0; b < a; b++) cross[a][b] += x[a] * x[b];
            }
        }
        for (int a = 0; a < K; a++) {
            assertEquals(0, sum[a] / n, 0.01, "mean of class " + a);
            assertEquals(1, sumSq[a] / n, 0.02, "variance of class " + a);
            for (int b = 0; b < a; b++) {
                double corr = cross[a][b] / n / Math.sqrt(sumSq[a] / n * sumSq[b] / n);
                assertEquals(AssumptionSet.CORRELATION[a][b], corr, 0.02, "corr " + a + "," + b);
            }
        }
        assertTrue(max <= Shocks.CAP / Shocks.CAPPED_SD + 1e-12, "capped: " + max);
    }

    @Test
    void tailsAreFatterThanANormals() {
        // A t(5) puts noticeably more mass beyond 3 sd than a normal's 0.27%.
        int n = 400_000;
        int beyond = 0;
        SplittableRandom rng = new SplittableRandom(3);
        double[] z = new double[K];
        double[] x = new double[K];
        for (int i = 0; i < n; i++) {
            Shocks.draw(rng, z, x);
            if (Math.abs(x[0]) > 3) beyond++;
        }
        double share = (double) beyond / n;
        // Exact for an uncapped unit-variance t(5): 1.17%.
        assertTrue(share > 0.008 && share < 0.016, "share beyond 3 sd: " + share);
    }
}
