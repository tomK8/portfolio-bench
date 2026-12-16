package com.portfolio.domain.outlook;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One line of the portfolio as the simulator takes it: either a holding split across classes, or
 * a bond held to maturity. Kept at holding level (rather than going straight to a {@link Book})
 * because a what-if sells <em>holdings</em> — a fund cannot be sold by the slice.
 *
 * @param id      stable key: the internal symbol, {@code cash:<account>|<ccy>} for a cash balance,
 *                or {@code new:…} for what a move buys
 * @param weights class → share of the holding, summing to one; empty for a bond
 * @param bond    set for a bond held to maturity, {@code null} otherwise
 */
public record Position(String id, String label, double gbp, Map<OutlookClass, Double> weights,
                       Book.Bond bond) {

    /** Key of the pseudo-class every bond held to maturity is grouped under in an exposure table. */
    public static final String BONDS = "BONDS_HELD";

    public Position {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("A position needs an id");
        if (label == null) label = id;
        weights = weights == null ? Map.of() : Map.copyOf(weights);
        if (bond == null && weights.isEmpty()) {
            throw new IllegalArgumentException(id + " has neither a class mapping nor a bond");
        }
    }

    public static Position mapped(String id, String label, double gbp, Map<OutlookClass, Double> weights) {
        return new Position(id, label, gbp, weights, null);
    }

    public static Position bond(String id, String label, double gbp, double yield, double yearsToMaturity) {
        return new Position(id, label, gbp, Map.of(), new Book.Bond(label, gbp, yield, yearsToMaturity));
    }

    public boolean isBond() {
        return bond != null;
    }

    /** Pounds of this position in {@code c}. */
    public double exposureTo(OutlookClass c) {
        Double w = weights.get(c);
        return w == null ? 0 : gbp * w;
    }

    /** The same position at a different size; its split is unchanged — a sale is pro rata. */
    public Position resized(double newGbp) {
        if (bond != null) {
            return new Position(id, label, newGbp, weights,
                    new Book.Bond(bond.label(), newGbp, bond.yield(), bond.yearsToMaturity()));
        }
        return new Position(id, label, newGbp, weights, null);
    }

    /** Collapses positions into the per-class book the engine simulates. */
    public static Book toBook(List<Position> positions) {
        Map<OutlookClass, Double> byClass = new EnumMap<>(OutlookClass.class);
        List<Book.Bond> bonds = new java.util.ArrayList<>();
        for (Position p : positions) {
            if (p.isBond()) {
                bonds.add(p.bond());
                continue;
            }
            p.weights().forEach((c, w) -> byClass.merge(c, p.gbp() * w, Double::sum));
        }
        return Book.of(byClass, bonds);
    }

    /**
     * Pounds per class, with every bond held to maturity under {@link #BONDS} — the table that
     * shows what a move actually changed, side effects included.
     */
    public static Map<String, Double> exposures(List<Position> positions) {
        Map<String, Double> out = new LinkedHashMap<>();
        for (OutlookClass c : OutlookClass.values()) out.put(c.name(), 0.0);
        out.put(BONDS, 0.0);
        for (Position p : positions) {
            if (p.isBond()) {
                out.merge(BONDS, p.gbp(), Double::sum);
                continue;
            }
            p.weights().forEach((c, w) -> out.merge(c.name(), p.gbp() * w, Double::sum));
        }
        return out;
    }
}
