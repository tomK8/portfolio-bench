package com.portfolio.domain.outlook;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * A what-if: move {@code amountGbp} from a holding or a class into a class, cash, or a bond held to
 * maturity.
 *
 * <p><b>A move sells holdings, never slices.</b> Moving £X "from Tech" takes it from every holding
 * with Tech in it, in proportion to the Tech each holds — and a holding is sold pro rata across
 * all its classes, because that is the only trade there is: a fund cannot be sold by the slice.
 * So £10k out of Tech that partly comes from EQQQ also takes EQQQ's non-tech share with it, and
 * the Tech exposure falls by a little less than £10k. The exposure table on screen shows both.
 * The alternative — debit exactly £X of Tech and nothing else — describes a portfolio no trade
 * produces.
 */
public record Move(From from, To to, double amountGbp) {

    /** Where the money comes from. */
    public sealed interface From permits FromHolding, FromClass {
    }

    /** Sell this holding (by {@link Position#id()}). */
    public record FromHolding(String id) implements From {
    }

    /** Sell across every holding with exposure to {@code cls}, in proportion to that exposure. */
    public record FromClass(OutlookClass cls) implements From {
    }

    /** Where it goes. */
    public sealed interface To permits ToClass, ToBond {
    }

    /** Into a market class or cash. */
    public record ToClass(OutlookClass cls) implements To {
    }

    /**
     * Into a bond held to maturity at {@code yield} (fraction), maturing {@code yearsToMaturity}
     * from today.
     */
    public record ToBond(String label, double yield, double yearsToMaturity) implements To {
    }

    /** One holding sold to fund the move. */
    public record Sale(String id, String label, double gbp) {
    }

    /** The portfolio after the move, and what was sold to make it. */
    public record Applied(List<Position> positions, List<Sale> sales, String description) {
    }

    /** Tolerance on "more than you hold": pennies of rounding in the posted amount. */
    private static final double PENNY = 0.01;

    public Move {
        if (from == null || to == null) throw new IllegalArgumentException("A move needs a from and a to");
        if (!(amountGbp > 0) || !Double.isFinite(amountGbp)) {
            throw new IllegalArgumentException("Amount to move must be more than £0");
        }
        if (from instanceof FromClass fc && to instanceof ToClass tc && fc.cls() == tc.cls()) {
            throw new IllegalArgumentException("From and to are the same class");
        }
    }

    public Applied apply(List<Position> positions) {
        List<Position> out = new ArrayList<>(positions);
        List<Sale> sales = new ArrayList<>();
        String fromLabel;
        double moved; // what was sold, which is what gets bought: a move neither makes nor loses money
        switch (from) {
            case FromHolding h -> {
                int i = indexOf(out, h.id());
                if (i < 0) throw new IllegalArgumentException("Nothing held under " + h.id());
                Position p = out.get(i);
                if (amountGbp > p.gbp() + PENNY) {
                    throw new IllegalArgumentException(gbp(amountGbp) + " is more than the "
                            + gbp(p.gbp()) + " held in " + p.label());
                }
                moved = Math.min(amountGbp, p.gbp());
                out.set(i, p.resized(p.gbp() - moved));
                sales.add(new Sale(p.id(), p.label(), moved));
                fromLabel = p.label();
            }
            case FromClass fc -> {
                // An overdrawn cash box is negative exposure: it counts against what is held (the
                // net), but nothing can be sold from it, so the shares are of the positive part.
                // Dividing by the net instead sells more than the amount and the book shrinks.
                double net = 0;
                double sellable = 0;
                for (Position p : out) {
                    double e = p.exposureTo(fc.cls());
                    net += e;
                    if (e > 0) sellable += e;
                }
                if (!(net > 0)) throw new IllegalArgumentException("Nothing is held in " + fc.cls().label());
                if (amountGbp > net + PENNY) {
                    throw new IllegalArgumentException(gbp(amountGbp) + " is more than the "
                            + gbp(net) + " held in " + fc.cls().label());
                }
                moved = Math.min(amountGbp, net);
                for (int i = 0; i < out.size(); i++) {
                    Position p = out.get(i);
                    double e = p.exposureTo(fc.cls());
                    if (!(e > 0)) continue;
                    double sold = moved * e / sellable;
                    out.set(i, p.resized(Math.max(0, p.gbp() - sold)));
                    sales.add(new Sale(p.id(), p.label(), sold));
                }
                sales.sort(Comparator.comparingDouble(Sale::gbp).reversed());
                fromLabel = fc.cls().label();
            }
        }
        String toLabel;
        switch (to) {
            case ToClass tc -> {
                out.add(Position.mapped("new:" + tc.cls().name(), "Moved into " + tc.cls().label(),
                        moved, Map.of(tc.cls(), 1.0)));
                toLabel = tc.cls().label();
            }
            case ToBond b -> {
                out.add(Position.bond("new:bond", b.label(), moved, b.yield(), b.yearsToMaturity()));
                toLabel = b.label();
            }
        }
        return new Applied(List.copyOf(out), List.copyOf(sales),
                "Move " + gbp(amountGbp) + " from " + fromLabel + " to " + toLabel);
    }

    private static int indexOf(List<Position> positions, String id) {
        for (int i = 0; i < positions.size(); i++) {
            if (positions.get(i).id().equals(id)) return i;
        }
        return -1;
    }

    private static String gbp(double v) {
        return String.format(java.util.Locale.UK, "£%,.0f", v);
    }
}
