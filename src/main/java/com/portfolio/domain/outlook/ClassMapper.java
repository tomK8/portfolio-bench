package com.portfolio.domain.outlook;

import com.portfolio.domain.Instruments;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The default answer to "what is this holding, as the simulator sees it" — derived from what the
 * app already knows about it, never read from a list of holdings.
 *
 * <p>Resolution order, first match wins:
 * <ol>
 *   <li><b>What the wrapper is</b> ({@link Instruments#assetClassOf}): a money-market or T-bill
 *       fund is cash, a bullion ETC is gold, a gilt ETF is the gilt fund. Individual gilts never
 *       reach this class — they are bonds held to maturity, with their own yield and date.</li>
 *   <li><b>Tech</b> — the AI/Tech share the Allocation tab's look-through already computes: the
 *       Technology sector plus the named AI/Tech businesses filed elsewhere. A fund contributes
 *       its Tech share and only that: <b>Tech is the one slice carved out of a mixed fund</b>,
 *       because a regional class's assumptions already describe that region's own healthcare
 *       and property companies. Carving those out too would count them twice.</li>
 *   <li><b>Healthcare / REITs</b> for holdings that <em>are</em> healthcare or property — a
 *       majority of the position in that sector, whether a stock or a fund.</li>
 *   <li><b>Region</b>: a stock by Yahoo's country for it; a fund by the countries of its named
 *       holdings, split in their proportions, when those cover at least
 *       {@value #MIN_NAMED_COVERAGE} of it. Yahoo publishes no country mix for funds, so below
 *       that the fund is left unmapped rather than guessed.</li>
 * </ol>
 *
 * <p><b>An unresolved holding is unmapped, never defaulted.</b> It carries a reason, the service
 * leaves it out of both portfolios and names it, and the user maps it by hand. A quiet fallback
 * to some class would be wrong with nothing on screen to say so.
 *
 * <p>The country lists are MSCI's developed and emerging markets. A country on neither — a
 * Crown Dependency, a tax-haven domicile — is unresolved, for the same reason: a missing country
 * surfaces by name, a wrongly listed one never would.
 */
public final class ClassMapper {

    /** Share of a fund its named holdings must cover before their countries place it. */
    public static final double MIN_NAMED_COVERAGE = 0.25;

    /** Share of a position in one sector that makes it a Healthcare / REITs holding. */
    public static final double SECTOR_MAJORITY = 0.5;

    /**
     * A Tech share or remainder below this is rounding, not exposure. The look-through absorbs
     * pennies into its largest bucket, so an all-semiconductor fund arrives at 99.97% Tech, and
     * splitting the 0.03% left over by country printed a £1 "Emerging markets" row.
     */
    static final double CRUMB = 0.005;

    enum Region {
        US(OutlookClass.US_EQUAL_WEIGHT),
        UK(OutlookClass.UK_EQUITIES),
        DEVELOPED(OutlookClass.DEVELOPED_EX_US),
        EMERGING(OutlookClass.EMERGING_MARKETS);

        final OutlookClass cls;

        Region(OutlookClass cls) {
            this.cls = cls;
        }
    }

    private static final Set<String> DEVELOPED = Set.of(
            "canada", "ireland", "france", "germany", "netherlands", "belgium", "luxembourg",
            "switzerland", "austria", "italy", "spain", "portugal", "denmark", "sweden", "norway",
            "finland", "japan", "australia", "new zealand", "hong kong", "singapore", "israel");

    private static final Set<String> EMERGING = Set.of(
            "china", "taiwan", "india", "south korea", "korea", "brazil", "saudi arabia",
            "south africa", "mexico", "indonesia", "thailand", "malaysia", "united arab emirates",
            "qatar", "kuwait", "poland", "turkey", "chile", "philippines", "greece", "peru",
            "hungary", "czech republic", "colombia", "egypt");

    /**
     * What is known about one holding.
     *
     * @param fund                 whether the look-through resolved it as a fund
     * @param aiTechShare          share of the position in the AI/Tech theme (0–1)
     * @param healthcareShare      share of the position in the Healthcare sector
     * @param realEstateShare      share of the position in the Real Estate sector
     * @param country              Yahoo's country for a stock; {@code null} when it gives none
     * @param quoteCurrency        the quote's currency ({@code GBp}, {@code USD} …), or null
     * @param namedCountryWeights  a fund's named holdings: country → their summed weight in it
     * @param fetched              whether any fundamentals row exists for it yet
     */
    public record Facts(String symbol, boolean fund, double aiTechShare, double healthcareShare,
                        double realEstateShare, String country, String quoteCurrency,
                        Map<String, Double> namedCountryWeights, boolean fetched) {
        public Facts {
            namedCountryWeights = namedCountryWeights == null ? Map.of() : Map.copyOf(namedCountryWeights);
        }
    }

    /**
     * A holding's split across classes, summing to one, and why. {@code weights} is empty when it
     * could not be placed; {@link #reason} then says what is missing.
     */
    public record Mapping(Map<OutlookClass, Double> weights, String reason) {
        public Mapping {
            weights = weights == null ? Map.of() : Map.copyOf(weights);
        }

        public boolean resolved() {
            return !weights.isEmpty();
        }
    }

    public Mapping defaultFor(Facts f) {
        switch (Instruments.assetClassOf(f.symbol())) {
            case CASH_EQUIVALENT -> {
                return single(OutlookClass.CASH, "Money-market / T-bill fund"
                        + (isSterling(f.quoteCurrency()) || f.quoteCurrency() == null ? ""
                        : " in " + f.quoteCurrency() + " — earns the sterling cash rate, no currency risk"));
            }
            case COMMODITY -> {
                return single(OutlookClass.GOLD, "Bullion ETC");
            }
            case GILT -> {
                return single(OutlookClass.GILT_FUND, "Gilt fund, market-priced");
            }
            default -> {
                // fall through to the look-through rules
            }
        }

        double tech = clamp(f.aiTechShare());
        if (tech < CRUMB) tech = 0;
        if (tech > 1 - CRUMB) tech = 1;
        double rest = 1 - tech;
        String techNote = f.fund()
                ? "Tech " + pct(tech) + " by AI/Tech look-through"
                : "AI/Tech theme";
        if (rest == 0) return single(OutlookClass.TECH, techNote);

        Placement p = placeRemainder(f);
        String prefix = tech > 0 ? techNote + "; rest " : "";
        if (p.shares() == null) {
            return new Mapping(Map.of(), (prefix.isEmpty() ? "" : prefix + "unplaced — ") + p.reason());
        }
        Map<OutlookClass, Double> w = new EnumMap<>(OutlookClass.class);
        if (tech > 0) w.put(OutlookClass.TECH, tech);
        p.shares().forEach((cls, share) -> w.merge(cls, rest * share, Double::sum));
        return new Mapping(w, prefix + p.reason());
    }

    private record Placement(Map<OutlookClass, Double> shares, String reason) {
        static Placement to(OutlookClass c, String reason) {
            return new Placement(Map.of(c, 1.0), reason);
        }

        static Placement none(String reason) {
            return new Placement(null, reason);
        }
    }

    private static Placement placeRemainder(Facts f) {
        if (f.healthcareShare() >= SECTOR_MAJORITY) {
            return Placement.to(OutlookClass.HEALTHCARE, f.fund() ? "healthcare fund" : "healthcare sector");
        }
        if (f.realEstateShare() >= SECTOR_MAJORITY) {
            return Placement.to(OutlookClass.REITS, f.fund() ? "property fund" : "real-estate sector");
        }
        return f.fund() ? placeFund(f) : placeStock(f);
    }

    private static Placement placeStock(Facts f) {
        if (f.country() == null || f.country().isBlank()) {
            if (!f.fetched()) return Placement.none("no fundamentals fetched yet — the next refresh fills it");
            if (isSterling(f.quoteCurrency())) {
                return Placement.to(OutlookClass.UK_EQUITIES, "London listing (the feed gives no country)");
            }
            return Placement.none("the feed gives no country for it");
        }
        Region r = regionOf(f.country());
        if (r == null) {
            return Placement.none(f.country() + " is on neither the developed nor the emerging-markets list");
        }
        return Placement.to(r.cls, "country: " + f.country());
    }

    private static Placement placeFund(Facts f) {
        Map<Region, Double> byRegion = new EnumMap<>(Region.class);
        double covered = 0;
        for (Map.Entry<String, Double> e : f.namedCountryWeights().entrySet()) {
            Region r = regionOf(e.getKey());
            double w = e.getValue() == null ? 0 : e.getValue();
            if (r == null || !(w > 0)) continue;
            byRegion.merge(r, w, Double::sum);
            covered += w;
        }
        if (covered < MIN_NAMED_COVERAGE) {
            return Placement.none("no country mix is published for a fund, and its named holdings with a known "
                    + "country cover " + pct(covered) + " of it (needs " + pct(MIN_NAMED_COVERAGE) + ")");
        }
        Map<OutlookClass, Double> shares = new EnumMap<>(OutlookClass.class);
        Map<String, String> parts = new LinkedHashMap<>();
        for (Map.Entry<Region, Double> e : byRegion.entrySet()) {
            double share = e.getValue() / covered;
            shares.merge(e.getKey().cls, share, Double::sum);
            parts.put(e.getKey().cls.label(), pct(share));
        }
        String split = shares.size() == 1
                ? shares.keySet().iterator().next().label()
                : String.join(", ", parts.entrySet().stream().map(p -> p.getKey() + " " + p.getValue()).toList());
        return new Placement(shares, split + " by its named holdings (" + pct(covered) + " of the fund)");
    }

    /** The region a Yahoo country name falls in, or {@code null} when it is on neither list. */
    static Region regionOf(String country) {
        if (country == null) return null;
        String c = country.trim().toLowerCase(Locale.ROOT);
        if (c.equals("united states") || c.equals("usa") || c.equals("us")) return Region.US;
        if (c.equals("united kingdom") || c.equals("uk")) return Region.UK;
        if (DEVELOPED.contains(c)) return Region.DEVELOPED;
        if (EMERGING.contains(c)) return Region.EMERGING;
        return null;
    }

    static boolean isSterling(String ccy) {
        return ccy != null && (ccy.equals("GBP") || ccy.equals("GBp") || ccy.equalsIgnoreCase("GBX"));
    }

    private static Mapping single(OutlookClass c, String reason) {
        return new Mapping(Map.of(c, 1.0), reason);
    }

    private static double clamp(double v) {
        if (!(v > 0)) return 0;
        return Math.min(v, 1);
    }

    static String pct(double share) {
        return Math.round(share * 100) + "%";
    }
}
