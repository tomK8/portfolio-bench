package com.portfolio.domain.outlook;

import java.util.Arrays;
import java.util.List;

/**
 * One set of capital-market assumptions: per market class, a <b>geometric</b> annual return and a
 * volatility, both in sterling and before inflation.
 *
 * <p><b>The return is the typical growth rate, not the arithmetic average.</b> A class's median
 * outcome over {@code T} years is {@code (1 + return)^T}: the simulator draws each year's log
 * return as {@code ln(1 + return)} plus a symmetric shock, and a sum of symmetric shocks has its
 * median at zero.
 *
 * <p><b>The volatility is the standard deviation of the annual log return.</b> It is the only
 * reading under which the user's own check holds — £100k of UK equities for 9.5 years has a worst
 * 1-in-10 of roughly £105–110k (this model: ~£108k). Reading it as the spread of simple returns
 * gives ~£113k. With fat-tailed log returns it is also the only reading that exists: a log-t has
 * no finite variance of simple returns to scale to.
 *
 * <p>Currency risk on non-sterling assets is inside these numbers. Non-sterling holdings are
 * valued at today's exchange rate and carry no separate FX path.
 *
 * <p>Phase 1 ships three fixed sets. The arrays are indexed by {@link OutlookClass#index()}.
 */
public record AssumptionSet(String id, String label, double[] returns, double[] vols) {

    /**
     * Same for every set. Row/column order is {@link OutlookClass#MARKET}. Positive definite
     * (smallest eigenvalue ≈ 0.065), which {@code ShocksTest} pins: the Cholesky factor the
     * shocks are drawn through does not exist otherwise.
     */
    static final double[][] CORRELATION = {
            //  Tech  USEW  DevX  UK    EM    SCV   HC    REIT  Gold  Gilt
            {1.00, 0.80, 0.70, 0.55, 0.70, 0.65, 0.55, 0.45, 0.05, 0.10},
            {0.80, 1.00, 0.80, 0.70, 0.70, 0.88, 0.70, 0.60, 0.05, 0.15},
            {0.70, 0.80, 1.00, 0.85, 0.78, 0.80, 0.70, 0.60, 0.15, 0.15},
            {0.55, 0.70, 0.85, 1.00, 0.70, 0.72, 0.65, 0.65, 0.10, 0.20},
            {0.70, 0.70, 0.78, 0.70, 1.00, 0.72, 0.55, 0.50, 0.25, 0.10},
            {0.65, 0.88, 0.80, 0.72, 0.72, 1.00, 0.60, 0.65, 0.10, 0.10},
            {0.55, 0.70, 0.70, 0.65, 0.55, 0.60, 1.00, 0.50, 0.10, 0.20},
            {0.45, 0.60, 0.60, 0.65, 0.50, 0.65, 0.50, 1.00, 0.15, 0.45},
            {0.05, 0.05, 0.15, 0.10, 0.25, 0.10, 0.10, 0.15, 1.00, 0.25},
            {0.10, 0.15, 0.15, 0.20, 0.10, 0.10, 0.20, 0.45, 0.25, 1.00}};

    /** Volatility (% a year), the same in every built-in set. */
    private static final double[] VOLS_PCT = {26, 17, 16, 14, 19, 21, 14, 18, 16, 7};

    public static final AssumptionSet CONSENSUS = ofPercent("consensus", "Consensus",
            5.0, 6.0, 6.0, 6.75, 5.0, 6.5, 6.0, 6.5, 4.5, 5.4);

    public static final AssumptionSet TECH_FRIENDLY = ofPercent("tech-friendly", "Tech-friendly",
            8.0, 6.5, 6.5, 6.5, 6.0, 6.5, 6.0, 6.5, 5.0, 5.4);

    public static final AssumptionSet VALUATION_BEAR = ofPercent("valuation-bear", "Valuation-bear",
            2.0, 4.5, 5.5, 6.5, 4.5, 6.0, 5.5, 6.0, 4.5, 5.4);

    public static final List<AssumptionSet> BUILT_IN = List.of(CONSENSUS, TECH_FRIENDLY, VALUATION_BEAR);

    public AssumptionSet {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("An assumption set needs an id");
        if (label == null || label.isBlank()) label = id;
        if (returns == null || returns.length != OutlookClass.MARKET_COUNT
                || vols == null || vols.length != OutlookClass.MARKET_COUNT) {
            throw new IllegalArgumentException("An assumption set needs a return and a volatility for each of the "
                    + OutlookClass.MARKET_COUNT + " market classes");
        }
        for (int k = 0; k < returns.length; k++) {
            if (!(returns[k] > -1) || !Double.isFinite(returns[k])) {
                throw new IllegalArgumentException("Return for " + OutlookClass.MARKET.get(k).label()
                        + " must be above -100%");
            }
            if (!(vols[k] >= 0) || !Double.isFinite(vols[k])) {
                throw new IllegalArgumentException("Volatility for " + OutlookClass.MARKET.get(k).label()
                        + " must be zero or more");
            }
        }
        returns = returns.clone();
        vols = vols.clone();
    }

    /** Annual geometric return of a market class, as a fraction. */
    public double returnOf(OutlookClass c) {
        return returns[c.index()];
    }

    /** Annual volatility (sd of the log return) of a market class, as a fraction. */
    public double volOf(OutlookClass c) {
        return vols[c.index()];
    }

    @Override
    public double[] returns() {
        return returns.clone();
    }

    @Override
    public double[] vols() {
        return vols.clone();
    }

    /** The built-in set with this id, or {@code null}. */
    public static AssumptionSet byId(String id) {
        if (id == null) return null;
        for (AssumptionSet s : BUILT_IN) {
            if (s.id.equalsIgnoreCase(id.trim())) return s;
        }
        return null;
    }

    private static AssumptionSet ofPercent(String id, String label, double... returnsPct) {
        double[] r = Arrays.stream(returnsPct).map(p -> p / 100).toArray();
        double[] v = Arrays.stream(VOLS_PCT).map(p -> p / 100).toArray();
        return new AssumptionSet(id, label, r, v);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof AssumptionSet s && id.equals(s.id) && label.equals(s.label)
                && Arrays.equals(returns, s.returns) && Arrays.equals(vols, s.vols);
    }

    @Override
    public int hashCode() {
        return 31 * id.hashCode() + Arrays.hashCode(returns);
    }

    @Override
    public String toString() {
        return label;
    }
}
