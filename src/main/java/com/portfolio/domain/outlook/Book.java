package com.portfolio.domain.outlook;

import java.util.List;
import java.util.Map;

/**
 * A portfolio as the simulator sees it: pounds in each market class, pounds of cash, and each bond
 * held to maturity on its own.
 *
 * <p><b>Buy and hold is what makes this enough.</b> With no rebalancing, every holding's slice of
 * a class follows that class's path, so a book's value in any scenario is
 * {@code Σ classGbp × growth(class) + cash × (1 + c)^t + Σ bond(t)} — which holding a slice sits
 * in stops mattering once the slices are added up. Two funds that are each half Tech grow exactly
 * like one holding that is all Tech at the same total.
 *
 * @param marketGbp pounds per market class, indexed by {@link OutlookClass#index()}
 */
public record Book(double[] marketGbp, double cashGbp, List<Bond> bonds) {

    /**
     * A bond held to maturity: it grows at its yield with no price risk until it matures, and the
     * proceeds then earn the cash rate. Coupons are taken as reinvested at the yield, which is what
     * a yield to maturity assumes.
     *
     * @param yield            annual yield to maturity, as a fraction
     * @param yearsToMaturity  from today; zero for a bond already due
     */
    public record Bond(String label, double gbp, double yield, double yearsToMaturity) {
        public Bond {
            if (!Double.isFinite(gbp)) throw new IllegalArgumentException("Bond value must be finite");
            if (!(yield > -1) || !Double.isFinite(yield)) {
                throw new IllegalArgumentException("Bond yield must be above -100%");
            }
            if (!Double.isFinite(yearsToMaturity)) throw new IllegalArgumentException("Bond maturity must be finite");
            yearsToMaturity = Math.max(0, yearsToMaturity);
        }

        /** Value after {@code t} years when matured proceeds earn {@code cashRate}. */
        public double valueAt(double t, double cashRate) {
            double held = Math.min(t, yearsToMaturity);
            double after = Math.max(0, t - yearsToMaturity);
            return gbp * Math.pow(1 + yield, held) * Math.pow(1 + cashRate, after);
        }
    }

    public Book {
        if (marketGbp == null || marketGbp.length != OutlookClass.MARKET_COUNT) {
            throw new IllegalArgumentException("A book needs one figure per market class");
        }
        marketGbp = marketGbp.clone();
        bonds = bonds == null ? List.of() : List.copyOf(bonds);
    }

    /** A book from per-class pounds; {@link OutlookClass#CASH} goes to cash. */
    public static Book of(Map<OutlookClass, Double> byClass, List<Bond> bonds) {
        double[] market = new double[OutlookClass.MARKET_COUNT];
        double cash = 0;
        for (Map.Entry<OutlookClass, Double> e : byClass.entrySet()) {
            if (e.getValue() == null) continue;
            if (e.getKey().isMarket()) market[e.getKey().index()] += e.getValue();
            else cash += e.getValue();
        }
        return new Book(market, cash, bonds);
    }

    @Override
    public double[] marketGbp() {
        return marketGbp.clone();
    }

    double market(int k) {
        return marketGbp[k];
    }

    /** Today's value of everything in the book. */
    public double totalGbp() {
        double t = cashGbp;
        for (double v : marketGbp) t += v;
        for (Bond b : bonds) t += b.gbp();
        return t;
    }

    /** The part with no random path — cash and bonds — after {@code t} years. */
    public double riskFreeValueAt(double t, double cashRate) {
        double v = cashGbp * Math.pow(1 + cashRate, t);
        for (Bond b : bonds) v += b.valueAt(t, cashRate);
        return v;
    }
}
