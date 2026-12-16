package com.portfolio.domain.outlook;

import java.util.Arrays;
import java.util.List;

/**
 * What a holding is modelled as in the Outlook simulator: ten market classes, each with its own
 * return path, plus cash, which grows at the cash rate with no risk.
 *
 * <p>Individual bonds held to maturity are deliberately <b>not</b> a class. Each carries its own
 * yield and its own maturity date, so pooling them would throw away the two numbers that decide
 * what they are worth; {@link Book.Bond} holds them one by one.
 *
 * <p>The declaration order of the ten market classes is the row and column order of
 * {@link AssumptionSet#CORRELATION} and of every per-class array in this package. Reordering a
 * constant silently re-pairs every return with another class's volatility, so
 * {@code OutlookClassTest} pins it.
 */
public enum OutlookClass {
    TECH("Tech"),
    US_EQUAL_WEIGHT("US equal-weight"),
    DEVELOPED_EX_US("Developed ex-US"),
    UK_EQUITIES("UK equities"),
    EMERGING_MARKETS("Emerging markets"),
    SMALL_CAP_VALUE("Small-cap value"),
    HEALTHCARE("Healthcare"),
    REITS("REITs"),
    GOLD("Gold"),
    GILT_FUND("Gilt fund"),
    CASH("Cash");

    /** The ten classes with a return path, in correlation-matrix order. */
    public static final List<OutlookClass> MARKET =
            Arrays.stream(values()).filter(OutlookClass::isMarket).toList();

    /** How many market classes there are — the length of every per-class array. */
    public static final int MARKET_COUNT = MARKET.size();

    private final String label;

    OutlookClass(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Whether this class has a random return path (everything but cash). */
    public boolean isMarket() {
        return this != CASH;
    }

    /** Position in the correlation matrix; only meaningful for a market class. */
    public int index() {
        if (!isMarket()) throw new IllegalStateException(this + " has no return path");
        return ordinal();
    }

    /**
     * The constant named by {@code name}, case-insensitively, or {@code null} for anything else.
     * Used on stored and posted values, where an unknown name is data to report, not a crash.
     */
    public static OutlookClass parse(String name) {
        if (name == null) return null;
        String n = name.trim().toUpperCase();
        for (OutlookClass c : values()) {
            if (c.name().equals(n)) return c;
        }
        return null;
    }
}
