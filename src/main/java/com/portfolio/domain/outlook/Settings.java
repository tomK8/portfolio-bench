package com.portfolio.domain.outlook;

/**
 * Everything a run depends on besides the book. Rates are fractions ({@code 0.04} for 4%).
 *
 * @param horizonYears may be fractional (9.5): the last year-step is then a part-year
 * @param hurdle       the growth rate today's value is held against — "worse than a gilt"
 */
public record Settings(AssumptionSet set, double horizonYears, double cashRate, double inflation,
                       double hurdle) {

    /** The longest horizon a run accepts. */
    public static final double MAX_HORIZON_YEARS = 30;

    public static final double DEFAULT_HORIZON_YEARS = 10;
    public static final double DEFAULT_CASH_RATE = 0.04;
    public static final double DEFAULT_INFLATION = 0.03;
    public static final double DEFAULT_HURDLE = 0.05;

    public static final Settings DEFAULT = new Settings(AssumptionSet.CONSENSUS, DEFAULT_HORIZON_YEARS,
            DEFAULT_CASH_RATE, DEFAULT_INFLATION, DEFAULT_HURDLE);

    public Settings {
        if (set == null) throw new IllegalArgumentException("Choose an assumption set");
        if (!(horizonYears > 0) || horizonYears > MAX_HORIZON_YEARS) {
            throw new IllegalArgumentException("Horizon must be more than 0 and at most "
                    + (int) MAX_HORIZON_YEARS + " years");
        }
        rate("Cash rate", cashRate);
        rate("Inflation", inflation);
        rate("Hurdle", hurdle);
    }

    private static void rate(String name, double r) {
        if (!Double.isFinite(r) || r <= -0.5 || r >= 0.5) {
            throw new IllegalArgumentException(name + " must be between -50% and 50% a year");
        }
    }

    /** What £1 today is worth in nominal pounds at the horizon: {@code (1 + inflation)^T}. */
    public double deflator() {
        return deflatorAt(horizonYears);
    }

    public double deflatorAt(double t) {
        return Math.pow(1 + inflation, t);
    }
}
