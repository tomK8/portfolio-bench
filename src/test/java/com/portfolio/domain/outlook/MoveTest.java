package com.portfolio.domain.outlook;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MoveTest {

    /** A Nasdaq-ish fund (70% Tech), a pure Tech stock, a UK stock, cash and a gilt. */
    private static List<Position> book() {
        return List.of(
                Position.mapped("EQQQ", "EQQQ", 10_000,
                        Map.of(OutlookClass.TECH, 0.7, OutlookClass.US_EQUAL_WEIGHT, 0.3)),
                Position.mapped("NVDA", "NVDA", 3_000, Map.of(OutlookClass.TECH, 1.0)),
                Position.mapped("BARC", "BARC", 5_000, Map.of(OutlookClass.UK_EQUITIES, 1.0)),
                Position.mapped("cash:II|GBP", "II · GBP cash", 2_000, Map.of(OutlookClass.CASH, 1.0)),
                Position.bond("GILT 4.5% 2028", "GILT 4.5% 2028", 8_000, 0.04, 1.5));
    }

    private static double total(List<Position> ps) {
        return ps.stream().mapToDouble(Position::gbp).sum();
    }

    @Test
    void movingFromAClassSellsWholeHoldingsInProportionToTheirExposure() {
        Move m = new Move(new Move.FromClass(OutlookClass.TECH), new Move.ToClass(OutlookClass.CASH), 5_000);
        Move.Applied a = m.apply(book());

        // Tech held: 7,000 in EQQQ + 3,000 in NVDA. £5k comes 70/30 from the two.
        assertEquals(2, a.sales().size());
        assertEquals("EQQQ", a.sales().get(0).id());
        assertEquals(3_500, a.sales().get(0).gbp(), 1e-9);
        assertEquals(1_500, a.sales().get(1).gbp(), 1e-9);

        Map<String, Double> before = Position.exposures(book());
        Map<String, Double> after = Position.exposures(a.positions());
        // EQQQ is sold whole-pro-rata, so its US slice goes too: Tech falls by less than £5k.
        assertEquals(10_000 - 2_450 - 1_500, after.get("TECH"), 1e-9);
        assertEquals(3_000 - 1_050, after.get("US_EQUAL_WEIGHT"), 1e-9);
        assertEquals(before.get("CASH") + 5_000, after.get("CASH"), 1e-9);
        assertEquals(total(book()), total(a.positions()), 1e-9, "a move never creates or destroys value");
        assertEquals("Move £5,000 from Tech to Cash", a.description());
    }

    @Test
    void movingFromAHoldingSellsThatHolding() {
        Move m = new Move(new Move.FromHolding("BARC"), new Move.ToClass(OutlookClass.SMALL_CAP_VALUE), 2_000);
        Move.Applied a = m.apply(book());
        assertEquals(List.of(new Move.Sale("BARC", "BARC", 2_000)), a.sales());
        Map<String, Double> after = Position.exposures(a.positions());
        assertEquals(3_000, after.get("UK_EQUITIES"), 1e-9);
        assertEquals(2_000, after.get("SMALL_CAP_VALUE"), 1e-9);
    }

    @Test
    void sellingAGiltShrinksTheBondAndCanBuyANewOne() {
        Move m = new Move(new Move.FromHolding("GILT 4.5% 2028"),
                new Move.ToBond("New bond 5.15% for 9.5y", 0.0515, 9.5), 8_000);
        Move.Applied a = m.apply(book());
        Book b = Position.toBook(a.positions());
        assertEquals(2, b.bonds().size());
        assertEquals(0, b.bonds().get(0).gbp(), 1e-9);
        assertEquals(8_000, b.bonds().get(1).gbp(), 1e-9);
        assertEquals(0.0515, b.bonds().get(1).yield());
        assertEquals(8_000, Position.exposures(a.positions()).get(Position.BONDS), 1e-9);
    }

    @Test
    void cashCanBeTheSource() {
        Move m = new Move(new Move.FromClass(OutlookClass.CASH), new Move.ToClass(OutlookClass.GOLD), 2_000);
        Move.Applied a = m.apply(book());
        assertEquals(0, Position.exposures(a.positions()).get("CASH"), 1e-9);
    }

    @Test
    void anOverdrawnCashBoxIsLeftAloneAndTheBookKeepsItsValue() {
        // Cash nets to £1,945: £2,000 in one box, £55 overdrawn in another.
        List<Position> ps = new java.util.ArrayList<>(book());
        ps.add(Position.mapped("cash:Roth|USD", "Roth · USD cash", -55, Map.of(OutlookClass.CASH, 1.0)));
        Move all = new Move(new Move.FromClass(OutlookClass.CASH), new Move.ToClass(OutlookClass.GOLD), 1_945);
        Move.Applied a = all.apply(ps);

        assertEquals(total(ps), total(a.positions()), 1e-9, "dividing by the net sold £55 too much");
        assertEquals(List.of(new Move.Sale("cash:II|GBP", "II · GBP cash", 1_945)), a.sales());
        assertEquals(-55, a.positions().get(5).gbp(), 1e-12, "nothing is sold from an overdraft");
        assertEquals(0, Position.exposures(a.positions()).get("CASH"), 1e-9);

        IllegalArgumentException tooMuch = assertThrows(IllegalArgumentException.class, () ->
                new Move(new Move.FromClass(OutlookClass.CASH), new Move.ToClass(OutlookClass.GOLD), 2_000).apply(ps));
        assertEquals("£2,000 is more than the £1,945 held in Cash", tooMuch.getMessage());
    }

    @Test
    void aMoveBuysWhatItSold() {
        // Inside the penny tolerance the sale is capped at the holding, and so is the purchase.
        Move m = new Move(new Move.FromHolding("NVDA"), new Move.ToClass(OutlookClass.GOLD), 3_000.004);
        assertEquals(total(book()), total(m.apply(book()).positions()), 1e-12);
    }

    @Test
    void aPennyOfRoundingOverTheHoldingIsAllowed() {
        Move m = new Move(new Move.FromHolding("NVDA"), new Move.ToClass(OutlookClass.CASH), 3_000.004);
        Move.Applied a = m.apply(book());
        assertEquals(0, a.positions().get(1).gbp(), 1e-9, "never negative");
    }

    @Test
    void refusesMovesThatCannotHappen() {
        assertThrows(IllegalArgumentException.class, () -> new Move(new Move.FromHolding("NVDA"),
                new Move.ToClass(OutlookClass.CASH), 0));
        assertThrows(IllegalArgumentException.class, () -> new Move(new Move.FromHolding("NVDA"),
                new Move.ToClass(OutlookClass.CASH), Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new Move(null, new Move.ToClass(OutlookClass.CASH), 1));
        assertThrows(IllegalArgumentException.class, () -> new Move(new Move.FromClass(OutlookClass.TECH),
                new Move.ToClass(OutlookClass.TECH), 1));

        IllegalArgumentException tooMuch = assertThrows(IllegalArgumentException.class,
                () -> new Move(new Move.FromHolding("NVDA"), new Move.ToClass(OutlookClass.CASH), 3_100).apply(book()));
        assertEquals("£3,100 is more than the £3,000 held in NVDA", tooMuch.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> new Move(new Move.FromHolding("NOPE"), new Move.ToClass(OutlookClass.CASH), 1).apply(book()));
        assertThrows(IllegalArgumentException.class,
                () -> new Move(new Move.FromClass(OutlookClass.TECH), new Move.ToClass(OutlookClass.CASH), 10_001).apply(book()));
        IllegalArgumentException none = assertThrows(IllegalArgumentException.class,
                () -> new Move(new Move.FromClass(OutlookClass.REITS), new Move.ToClass(OutlookClass.CASH), 1).apply(book()));
        assertTrue(none.getMessage().contains("REITs"));
    }
}
