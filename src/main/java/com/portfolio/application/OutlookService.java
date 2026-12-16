package com.portfolio.application;

import com.portfolio.domain.AssetClass;
import com.portfolio.domain.Instruments;
import com.portfolio.domain.SectorBucket;
import com.portfolio.domain.SectorClassifier;
import com.portfolio.domain.ShareClasses;
import com.portfolio.domain.model.GiltRef;
import com.portfolio.domain.model.QuoteSummary;
import com.portfolio.domain.outlook.AssumptionSet;
import com.portfolio.domain.outlook.Book;
import com.portfolio.domain.outlook.ClassMapper;
import com.portfolio.domain.outlook.Move;
import com.portfolio.domain.outlook.Outcome;
import com.portfolio.domain.outlook.OutlookClass;
import com.portfolio.domain.outlook.OutlookEngine;
import com.portfolio.domain.outlook.Position;
import com.portfolio.domain.outlook.Settings;
import com.portfolio.domain.outlook.Shocks;
import com.portfolio.persistence.FundamentalsRepository;
import com.portfolio.persistence.KeyValueStore;
import com.portfolio.persistence.OutlookMappingRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The Outlook tab: the spread of likely outcomes for the book as it stands, and for the book after
 * one what-if move, on the same simulated scenarios.
 *
 * <p><b>The book is the Allocation tab's book.</b> Values come from
 * {@link AllocationService#currentSnapshot()} — today's live-priced, share-class-folded replay —
 * and each holding's Tech share from the same {@link SectorClassifier} look-through the AI/Tech
 * tile prints, so this tab cannot disagree with that one about what is held or how much of it is
 * Tech. Gilts take HL's gross redemption yield and maturity date from {@link GiltBook}.
 *
 * <p><b>Left out, and said so.</b> A holding with no price, a gilt with no published yield, and a
 * holding neither the rules nor the user have mapped are each dropped from <em>both</em>
 * portfolios and listed by name with the reason, so the two columns always describe the same
 * money and the gap is on screen. Nothing is placed in a class by default-of-last-resort.
 *
 * <p>Reads degrade: a bad setting or an impossible move comes back as {@code error} on an
 * otherwise complete report (the holdings and the mapping table still render), never as an
 * exception. The two writes — save and reset an override — throw.
 */
public class OutlookService {

    private static final String CASH_SYMBOL = "CASH";
    private static final String CASH_PREFIX = "cash:";
    private static final DateTimeFormatter DATE_LABEL = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK);

    private final AllocationService allocationService;
    private final FundamentalsRepository fundamentalsRepo;
    private final SectorClassifier classifier;
    private final OutlookMappingRepository mappingRepo;
    private final KeyValueStore kv;
    private final ShareClassRegistry shareClasses;
    private final FundamentalsWarmer warmer;
    private final OutlookEngine engine;
    private final Clock clock;
    private final ClassMapper mapper = new ClassMapper();

    public OutlookService(AllocationService allocationService, FundamentalsRepository fundamentalsRepo,
                          SectorClassifier classifier, OutlookMappingRepository mappingRepo,
                          KeyValueStore kv, ShareClassRegistry shareClasses, FundamentalsWarmer warmer) {
        this(allocationService, fundamentalsRepo, classifier, mappingRepo, kv, shareClasses, warmer,
                new OutlookEngine(), Clock.systemDefaultZone());
    }

    /** Visible for tests: a smaller engine and a fixed today. */
    OutlookService(AllocationService allocationService, FundamentalsRepository fundamentalsRepo,
                   SectorClassifier classifier, OutlookMappingRepository mappingRepo,
                   KeyValueStore kv, ShareClassRegistry shareClasses, FundamentalsWarmer warmer,
                   OutlookEngine engine, Clock clock) {
        this.allocationService = allocationService;
        this.fundamentalsRepo = fundamentalsRepo;
        this.classifier = classifier;
        this.mappingRepo = mappingRepo;
        this.kv = kv;
        this.shareClasses = shareClasses == null ? ShareClassRegistry.NONE : shareClasses;
        this.warmer = warmer == null ? FundamentalsWarmer.disabled() : warmer;
        this.engine = engine;
        this.clock = clock;
    }

    // ---- request and payload ---------------------------------------------------------------------

    /**
     * One run. Every field is optional; settings default to {@link Settings#DEFAULT}. Rates are in
     * percent. A move needs all of {@code from}, {@code to} and {@code amountGbp}:
     * <ul>
     *   <li>{@code from} — {@code holding:<id>} or {@code class:<OutlookClass>}</li>
     *   <li>{@code to} — {@code class:<OutlookClass>}, {@code gilt:<symbol>} (yield and maturity
     *       from HL), or {@code bond} with {@code bondYieldPct} and optionally
     *       {@code bondMaturity} (default: the horizon)</li>
     * </ul>
     */
    public record RunRequest(String set, Double horizonYears, Double cashRatePct, Double inflationPct,
                             Double hurdlePct, String from, String to, Double amountGbp,
                             Double bondYieldPct, LocalDate bondMaturity) {

        public static RunRequest defaults() {
            return new RunRequest(null, null, null, null, null, null, null, null, null, null);
        }
    }

    public record OutlookReport(String asOf,
                                SettingsView settings,
                                List<SetOption> sets,
                                List<ClassOption> classes,
                                List<GiltOption> gilts,
                                List<HoldingRow> holdings,
                                double simulatedGbp,
                                double singleStockGbp,
                                List<Excluded> excluded,
                                Outcome current,
                                Outcome changed,
                                MoveView move,
                                List<ExposureRow> exposures,
                                List<String> warnings,
                                String error) {
    }

    /** What the run used — printed beside the results. Rates in percent. */
    public record SettingsView(String setId, String setLabel, double horizonYears, double cashRatePct,
                               double inflationPct, double hurdlePct, int scenarios, int tailDof,
                               double tailCapSd) {
    }

    public record SetOption(String id, String label, Map<String, Double> returnPct, Map<String, Double> volPct) {
    }

    public record ClassOption(String name, String label, boolean market) {
    }

    public record GiltOption(String symbol, double yieldPct, String maturity, String maturityLabel) {
    }

    /**
     * One holding in the mapping review.
     *
     * @param kind DEFAULT / OVERRIDE / UNMAPPED for a mapped holding, BOND for a gilt held to
     *             maturity, BOND_NO_YIELD for one HL has no yield or date for, CASH for a balance
     */
    public record HoldingRow(String id, String label, double gbp, String kind,
                             Map<OutlookClass, Double> weights, Map<OutlookClass, Double> defaultWeights,
                             String reason, String defaultReason, boolean editable,
                             Double yieldPct, String maturity) {
    }

    /** Left out of both portfolios. {@code gbp} is null when it could not even be valued. */
    public record Excluded(String label, Double gbp, String reason) {
    }

    public record MoveView(String description, List<Move.Sale> sales) {
    }

    public record ExposureRow(String key, String label, double currentGbp, Double changedGbp) {
    }

    // ---- the run -------------------------------------------------------------------------------

    public OutlookReport report(RunRequest req) {
        RunRequest r = req == null ? RunRequest.defaults() : req;
        List<String> warnings = new ArrayList<>();
        LocalDate today = LocalDate.now(clock);
        GiltBook gilts = GiltBook.read(kv);

        String error = null;
        Settings settings;
        try {
            settings = settings(r);
        } catch (IllegalArgumentException e) {
            error = e.getMessage();
            settings = null;
        }

        Assembled book = assemble(gilts, today, warnings);
        Settings shown = settings == null ? Settings.DEFAULT : settings;
        SettingsView view = new SettingsView(shown.set().id(), shown.set().label(), shown.horizonYears(),
                shown.cashRate() * 100, shown.inflation() * 100, shown.hurdle() * 100,
                engine.scenarios(), Shocks.DOF, Shocks.CAP);
        List<GiltOption> giltOptions = giltOptions(gilts, today);

        Outcome current = null;
        Outcome changed = null;
        MoveView moveView = null;
        List<ExposureRow> exposures = List.of();
        double simulated = book.positions().stream().mapToDouble(Position::gbp).sum();

        if (settings != null && error == null) {
            Move.Applied applied = null;
            try {
                Move move = move(r, settings, gilts, today);
                if (move != null) applied = move.apply(book.positions());
            } catch (IllegalArgumentException e) {
                error = e.getMessage();
            }
            if (book.positions().isEmpty()) {
                warnings.add("Nothing to simulate: no holding could be valued and mapped.");
            } else {
                List<Book> books = new ArrayList<>();
                books.add(Position.toBook(book.positions()));
                if (applied != null) books.add(Position.toBook(applied.positions()));
                List<Outcome> outcomes = engine.run(settings, books);
                current = outcomes.get(0);
                if (applied != null) {
                    changed = outcomes.get(1);
                    moveView = new MoveView(applied.description(), applied.sales());
                }
                exposures = exposures(book.positions(), applied == null ? null : applied.positions());
            }
        }

        return new OutlookReport(book.asOf(), view, setOptions(), classOptions(), giltOptions,
                book.rows(), simulated, book.singleStockGbp(), book.excluded(),
                current, changed, moveView, exposures, List.copyOf(warnings), error);
    }

    static Settings settings(RunRequest r) {
        AssumptionSet set = AssumptionSet.CONSENSUS;
        if (r.set() != null && !r.set().isBlank()) {
            set = AssumptionSet.byId(r.set());
            if (set == null) throw new IllegalArgumentException("Unknown assumption set: " + r.set());
        }
        return new Settings(set,
                orDefault(r.horizonYears(), Settings.DEFAULT_HORIZON_YEARS),
                pct(r.cashRatePct(), Settings.DEFAULT_CASH_RATE),
                pct(r.inflationPct(), Settings.DEFAULT_INFLATION),
                pct(r.hurdlePct(), Settings.DEFAULT_HURDLE));
    }

    private static Move move(RunRequest r, Settings settings, GiltBook gilts, LocalDate today) {
        boolean any = !blank(r.from()) || !blank(r.to()) || r.amountGbp() != null;
        if (!any) return null;
        if (blank(r.from())) throw new IllegalArgumentException("Choose where the money comes from");
        if (blank(r.to())) throw new IllegalArgumentException("Choose where the money goes");
        if (r.amountGbp() == null) throw new IllegalArgumentException("Enter an amount to move");

        Move.From from;
        String f = r.from().trim();
        if (f.startsWith("class:")) {
            from = new Move.FromClass(requireClass(f.substring(6)));
        } else if (f.startsWith("holding:") && f.length() > 8) {
            from = new Move.FromHolding(f.substring(8));
        } else {
            throw new IllegalArgumentException("Unrecognised source: " + f);
        }

        Move.To to;
        String t = r.to().trim();
        if (t.startsWith("class:")) {
            to = new Move.ToClass(requireClass(t.substring(6)));
        } else if (t.startsWith("gilt:")) {
            String symbol = t.substring(5);
            BigDecimal ytm = gilts.yields().get(symbol);
            GiltRef ref = gilts.refs().get(symbol);
            if (ytm == null || ref == null || ref.maturity() == null) {
                throw new IllegalArgumentException("HL publishes no yield and maturity for " + symbol);
            }
            double years = yearsBetween(today, ref.maturity());
            if (!(years > 0)) throw new IllegalArgumentException(symbol + " has already matured");
            to = new Move.ToBond(symbol + " at " + ytm.stripTrailingZeros().toPlainString() + "% to "
                    + DATE_LABEL.format(ref.maturity()), ytm.doubleValue() / 100, years);
        } else if (t.equals("bond")) {
            if (r.bondYieldPct() == null) throw new IllegalArgumentException("Enter the bond's yield");
            LocalDate maturity = r.bondMaturity() != null ? r.bondMaturity()
                    : today.plusDays(Math.round(settings.horizonYears() * 365.25));
            double years = yearsBetween(today, maturity);
            if (!(years > 0)) throw new IllegalArgumentException("The bond's maturity must be after today");
            to = new Move.ToBond("Bond at " + trimPct(r.bondYieldPct()) + "% to " + DATE_LABEL.format(maturity),
                    r.bondYieldPct() / 100, years);
        } else {
            throw new IllegalArgumentException("Unrecognised destination: " + t);
        }
        return new Move(from, to, r.amountGbp());
    }

    // ---- the book ------------------------------------------------------------------------------

    private record Assembled(String asOf, List<Position> positions, List<HoldingRow> rows,
                             List<Excluded> excluded, double singleStockGbp) {
    }

    private Assembled assemble(GiltBook gilts, LocalDate today, List<String> warnings) {
        AllocationService.CurrentSnapshot snapshot = allocationService.currentSnapshot();
        if (snapshot == null) {
            warnings.add("No cash-ledger transactions yet — there is no portfolio to simulate.");
            return new Assembled(null, List.of(), List.of(), List.of(), 0);
        }
        Map<String, FundamentalsRepository.Cached> cache = fundamentalsRepo.loadAll();
        Map<String, Map<OutlookClass, Double>> overrides = mappingRepo.loadAll();
        Map<String, BigDecimal> values = snapshot.point().symbolGbp();

        List<Position> positions = new ArrayList<>();
        List<HoldingRow> rows = new ArrayList<>();
        List<Excluded> excluded = new ArrayList<>();
        Set<String> awaiting = new LinkedHashSet<>();
        double singleStock = 0;

        for (Map.Entry<String, BigDecimal> e : values.entrySet()) {
            String symbol = e.getKey();
            if (e.getValue() == null || e.getValue().signum() == 0 || CASH_SYMBOL.equalsIgnoreCase(symbol)) continue;
            double gbp = e.getValue().doubleValue();

            if (Instruments.isBond(symbol)) {
                BigDecimal ytm = gilts.yields().get(symbol);
                GiltRef ref = gilts.refs().get(symbol);
                LocalDate maturity = ref == null ? null : ref.maturity();
                if (ytm == null || maturity == null) {
                    String why = "HL has published no " + (ytm == null ? "redemption yield" : "maturity date")
                            + " for it yet, so it cannot be held to maturity";
                    rows.add(new HoldingRow(symbol, symbol, gbp, "BOND_NO_YIELD", Map.of(), Map.of(),
                            why, why, false, ytm == null ? null : ytm.doubleValue(),
                            maturity == null ? null : maturity.toString()));
                    excluded.add(new Excluded(symbol, gbp, why));
                    continue;
                }
                String reason = "Held to maturity at " + ytm.stripTrailingZeros().toPlainString()
                        + "% (HL gross redemption yield) until " + DATE_LABEL.format(maturity)
                        + ", then cash";
                positions.add(Position.bond(symbol, symbol, gbp, ytm.doubleValue() / 100,
                        yearsBetween(today, maturity)));
                rows.add(new HoldingRow(symbol, symbol, gbp, "BOND", Map.of(), Map.of(), reason, reason,
                        false, ytm.doubleValue(), maturity.toString()));
                continue;
            }

            QuoteSummary quote = quoteFor(cache, symbol);
            SectorClassifier.Classification c = classifier.classify(new SectorClassifier.Position(
                    symbol, e.getValue(),
                    quote == null ? null : quote.labels().get("sector"),
                    quote == null ? Map.of() : quote.sectorWeights(),
                    constituentsOf(quote, cache)));
            ClassMapper.Mapping def = mapper.defaultFor(facts(symbol, gbp, c, quote, cache));
            if (quote == null) awaiting.add(symbol);

            Map<OutlookClass, Double> override = overrides.get(symbol);
            Map<OutlookClass, Double> effective = override != null ? override : def.weights();
            String kind = override != null ? "OVERRIDE" : def.resolved() ? "DEFAULT" : "UNMAPPED";
            String reason = override != null ? "Your mapping" : def.reason();
            rows.add(new HoldingRow(symbol, symbol, gbp, kind, ordered(effective), ordered(def.weights()),
                    reason, def.reason(), true, null, null));
            if (effective.isEmpty()) {
                excluded.add(new Excluded(symbol, gbp, "Not mapped to a class — " + def.reason()));
                continue;
            }
            positions.add(Position.mapped(symbol, symbol, gbp, effective));
            if (!c.fund() && Instruments.assetClassOf(symbol) == AssetClass.EQUITY) {
                singleStock += gbp;
            }
        }

        for (Map.Entry<String, BigDecimal> e : snapshot.cashGbpByAccountCcy().entrySet()) {
            if (e.getValue() == null || e.getValue().signum() == 0) continue;
            String key = e.getKey();
            String ccy = key.substring(key.indexOf('|') + 1);
            String label = key.replace("|", " · ") + " cash";
            String reason = "GBP".equals(ccy) ? "Cash balance"
                    : "Cash balance in " + ccy + " — earns the sterling cash rate, no currency risk";
            double gbp = e.getValue().doubleValue();
            positions.add(Position.mapped(CASH_PREFIX + key, label, gbp, Map.of(OutlookClass.CASH, 1.0)));
            rows.add(new HoldingRow(CASH_PREFIX + key, label, gbp, "CASH", Map.of(OutlookClass.CASH, 1.0),
                    Map.of(OutlookClass.CASH, 1.0), reason, reason, false, null, null));
        }

        ShareClasses folds = shareClasses.declared();
        for (Map.Entry<String, BigDecimal> q : snapshot.quantityBySymbol().entrySet()) {
            String listing = q.getKey();
            if (q.getValue() == null || q.getValue().signum() <= 0 || CASH_SYMBOL.equalsIgnoreCase(listing)) continue;
            if (values.containsKey(listing) || values.containsKey(folds.canonical(listing))) continue;
            excluded.add(new Excluded(listing, null, "No price, so it cannot be valued"));
        }

        warmer.warm(awaiting);
        rows.sort(Comparator.comparingDouble(HoldingRow::gbp).reversed());
        // Valued ones largest first; the ones that could not even be valued after them.
        excluded.sort(Comparator.comparing(Excluded::gbp, Comparator.nullsLast(Comparator.reverseOrder())));
        return new Assembled(snapshot.point().date(), List.copyOf(positions), List.copyOf(rows),
                List.copyOf(excluded), singleStock);
    }

    private static ClassMapper.Facts facts(String symbol, double gbp, SectorClassifier.Classification c,
                                           QuoteSummary quote, Map<String, FundamentalsRepository.Cached> cache) {
        double tech = gbp == 0 ? 0 : c.aiTechGbp().doubleValue() / gbp;
        Map<String, Double> named = new LinkedHashMap<>();
        if (c.fund() && quote != null) {
            for (QuoteSummary.FundHolding h : quote.topHoldings()) {
                QuoteSummary cq = quoteFor(cache, h.symbol());
                String country = cq == null ? null : cq.labels().get("country");
                if (country != null && h.weight() != null) named.merge(country, h.weight().doubleValue(), Double::sum);
            }
        }
        return new ClassMapper.Facts(symbol, c.fund(), tech,
                share(c.byBucket().get(SectorBucket.HEALTHCARE), gbp),
                share(c.byBucket().get(SectorBucket.REAL_ESTATE), gbp),
                quote == null ? null : quote.labels().get("country"),
                quote == null ? null : quote.currency(),
                named, quote != null);
    }

    /** The cached quote, or null when there is no usable row (never fetched, or the fetch failed). */
    private static QuoteSummary quoteFor(Map<String, FundamentalsRepository.Cached> cache, String symbol) {
        FundamentalsRepository.Cached c = cache.get(symbol);
        if (c == null || c.quote() == null || c.quote().missing()) return null;
        return c.quote();
    }

    /** Same constituent resolution the sector block uses: each named holding with its own sector. */
    private static List<SectorClassifier.Constituent> constituentsOf(
            QuoteSummary quote, Map<String, FundamentalsRepository.Cached> cache) {
        if (quote == null || quote.topHoldings().isEmpty()) return List.of();
        List<SectorClassifier.Constituent> out = new ArrayList<>();
        for (QuoteSummary.FundHolding h : quote.topHoldings()) {
            QuoteSummary q = quoteFor(cache, h.symbol());
            out.add(new SectorClassifier.Constituent(h.symbol(), h.weight(),
                    q == null ? null : q.labels().get("sector")));
        }
        return out;
    }

    // ---- overrides -----------------------------------------------------------------------------

    /**
     * Stores the user's split for {@code symbol}, in percent per class name. The shares must add
     * up to 100 (within half a percent, then normalised). Gilts and cash balances are not mapped
     * — they are what they are.
     */
    public void saveMapping(String symbol, Map<String, Double> sharesPct) {
        if (symbol == null || symbol.isBlank()) throw new IllegalArgumentException("Which holding?");
        String s = symbol.trim();
        if (Instruments.isBond(s)) {
            throw new IllegalArgumentException(s + " is held to maturity at its own yield; it has no class");
        }
        if (s.startsWith(CASH_PREFIX) || CASH_SYMBOL.equalsIgnoreCase(s)) {
            throw new IllegalArgumentException("A cash balance is always cash");
        }
        if (sharesPct == null || sharesPct.isEmpty()) throw new IllegalArgumentException("Give at least one class");
        Map<OutlookClass, Double> weights = new EnumMap<>(OutlookClass.class);
        double total = 0;
        for (Map.Entry<String, Double> e : sharesPct.entrySet()) {
            OutlookClass c = OutlookClass.parse(e.getKey());
            if (c == null) throw new IllegalArgumentException("Unknown class: " + e.getKey());
            Double v = e.getValue();
            if (v == null || v == 0) continue;
            if (!Double.isFinite(v) || v < 0) throw new IllegalArgumentException("Shares must be zero or more");
            weights.merge(c, v, Double::sum);
            total += v;
        }
        if (Math.abs(total - 100) > 0.5) {
            throw new IllegalArgumentException("The shares must add up to 100% (they add up to "
                    + trimPct(Math.round(total * 10) / 10.0) + "%)");
        }
        final double sum = total;
        weights.replaceAll((c, v) -> v / sum);
        mappingRepo.save(s, weights);
    }

    /** Drops the override for {@code symbol}; the derived default applies again. */
    public void resetMapping(String symbol) {
        if (symbol == null || symbol.isBlank()) throw new IllegalArgumentException("Which holding?");
        mappingRepo.delete(symbol.trim());
    }

    // ---- small helpers -------------------------------------------------------------------------

    private static List<ExposureRow> exposures(List<Position> before, List<Position> after) {
        Map<String, Double> a = Position.exposures(before);
        Map<String, Double> b = after == null ? null : Position.exposures(after);
        List<ExposureRow> out = new ArrayList<>();
        for (Map.Entry<String, Double> e : a.entrySet()) {
            Double changed = b == null ? null : b.get(e.getKey());
            boolean held = Math.abs(e.getValue()) > 0.005 || (changed != null && Math.abs(changed) > 0.005);
            if (!held) continue;
            OutlookClass c = OutlookClass.parse(e.getKey());
            String label = c == null ? "Bonds held to maturity" : c.label();
            out.add(new ExposureRow(e.getKey(), label, e.getValue(), changed));
        }
        return out;
    }

    private static List<SetOption> setOptions() {
        List<SetOption> out = new ArrayList<>();
        for (AssumptionSet s : AssumptionSet.BUILT_IN) {
            Map<String, Double> r = new LinkedHashMap<>();
            Map<String, Double> v = new LinkedHashMap<>();
            for (OutlookClass c : OutlookClass.MARKET) {
                r.put(c.name(), s.returnOf(c) * 100);
                v.put(c.name(), s.volOf(c) * 100);
            }
            out.add(new SetOption(s.id(), s.label(), r, v));
        }
        return out;
    }

    private static List<ClassOption> classOptions() {
        List<ClassOption> out = new ArrayList<>();
        for (OutlookClass c : OutlookClass.values()) out.add(new ClassOption(c.name(), c.label(), c.isMarket()));
        return out;
    }

    /** Every gilt HL prices with a yield and a future maturity, soonest first — the bond picker. */
    private static List<GiltOption> giltOptions(GiltBook gilts, LocalDate today) {
        List<GiltOption> out = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> e : gilts.yields().entrySet()) {
            GiltRef ref = gilts.refs().get(e.getKey());
            if (ref == null || ref.maturity() == null || !ref.maturity().isAfter(today)) continue;
            out.add(new GiltOption(e.getKey(), e.getValue().doubleValue(), ref.maturity().toString(),
                    DATE_LABEL.format(ref.maturity())));
        }
        out.sort(Comparator.comparing(GiltOption::maturity).thenComparing(GiltOption::symbol));
        return out;
    }

    private static Map<OutlookClass, Double> ordered(Map<OutlookClass, Double> w) {
        Map<OutlookClass, Double> out = new EnumMap<>(OutlookClass.class);
        if (w != null) out.putAll(w);
        return out;
    }

    private static double share(BigDecimal part, double whole) {
        if (part == null || whole == 0) return 0;
        return part.doubleValue() / whole;
    }

    static double yearsBetween(LocalDate from, LocalDate to) {
        return ChronoUnit.DAYS.between(from, to) / 365.25;
    }

    private static double orDefault(Double v, double d) {
        return v == null ? d : v;
    }

    private static double pct(Double v, double d) {
        return v == null ? d : v / 100;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static OutlookClass requireClass(String name) {
        OutlookClass c = OutlookClass.parse(name);
        if (c == null) throw new IllegalArgumentException("Unknown class: " + name);
        return c;
    }

    private static String trimPct(double v) {
        return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
    }
}
