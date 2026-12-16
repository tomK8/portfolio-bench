# Outlook — the forward Monte Carlo (Risk → Outlook)

Two questions about the next N years: what is the spread of likely outcomes for the book as it
stands, and what happens to the typical and the bad outcome if £X moves from A to B.
`GET /outlook` → `OutlookService.report` → `domain.outlook.OutlookEngine`. The panel is rendered by
`/js/outlook.js` (DOM-free helpers tested in `src/test/js/outlook.test.mjs`); `dashboard.js` only
calls `Outlook.setup` with its panel helpers. Phase 1 of a larger plan — what is deliberately not
here is listed at the end.

## The model, and the two places it departs from a literal reading of the spec

- **Ten market classes plus cash** (`OutlookClass`), each with a geometric annual return and a
  volatility per assumption set (`AssumptionSet`: Consensus, Tech-friendly, Valuation-bear) and one
  correlation matrix shared by all three. Individual gilts are **not** a class: each is a
  `Book.Bond` with its own yield and maturity.
- **Returns are geometric.** Each year's log return is `ln(1 + r)` plus a symmetric shock, so a
  class's median after `T` years is `(1 + r)^T`.
- **Volatility is the standard deviation of the annual *log* return.** This is the only reading under
  which the spec's own check holds: £100k of UK equities (6.75%, 14%) for 9.5 years has a worst
  1-in-10 of about £108k, inside the specified £105–110k. Read as the spread of simple returns it
  is about £113k. Under fat-tailed log returns it is also the only reading that exists — a log-t has
  no finite variance of simple returns to scale to.
- **Shocks are a multivariate t(5) with one heaviness per year.** Ten normals through the Cholesky
  factor of the matrix, all scaled by one `sqrt(3/χ²₅)` draw, so a turbulent year is turbulent for
  every class at once (`Shocks`). The `3` is the `(ν−2)/ν` rescale to unit variance; the linear
  correlation of a multivariate t is its scale matrix's, so both stated numbers hold.
- **Each shock is capped at ±8 sd and rescaled to unit variance.** The spec says t(5) with no cap.
  Uncapped, `E[e^X]` does not exist for a t-distributed `X`, so the **Average** and the
  **Moderate-risk score** (which averages `1/W`) have no value to converge to and are set by
  whichever extreme year the seed draws. Measured before building: pure Tech's average moved ±1%
  between seeds at 100,000 scenarios and **±5% at 200,000** — more scenarios made it worse, the
  signature of a mean that does not exist. Capped, it is about ±0.3%, and the median and
  percentiles do not move. Eight sd keeps every annual move on record: UK equities' 1974 (−55%) and
  1975 (+136%) are about six sd at 14%, and the cap still lets that class treble or lose two-thirds
  in a year. `Shocks.cappedVariance` computes the rescale from the t density, so the cap can move
  without a stale constant beside it.
- **Buy and hold collapses to class totals.** With no rebalancing each holding's slice of a class
  follows that class's path, so a book is `Σ class £ × growth + cash + bonds` and which holding a
  slice sits in stops mattering (`Book`). Bonds grow at their yield until maturity and the proceeds
  then earn the cash rate. A bond that outlives the horizon is valued at its accreted yield with
  **no rate risk at the horizon**, as specified — at a 10-year horizon that ignores about two years
  of duration on the longest gilt, more at shorter horizons.

## Repeatability and noise

- **200,000 scenarios in mirrored pairs, one random stream per pair**, seeded by `SEED` and the
  pair's index alone (SplitMix64 finaliser). The result therefore depends on nothing but the inputs:
  not on thread count, not on the book, not on the assumption set (a set only scales standardised
  shocks). Measured on a book-like mix: the median moves ±0.04% and P10/P90/average ±0.1–0.2%
  between seeds.
- **Both books in a run share every scenario** (common random numbers): `run(settings, books)` draws
  once and values every book on the same paths. A what-if's difference is the change, not sampling
  noise — stable to about ±£1k per £100k moved. A book's outcome is identical whether it runs alone
  or beside another (`OutlookEngineTest.booksInOneRunShareTheirScenarios`).
- **Mirrored pairs make a single class's median exact**, not merely close on average: the
  simulated log outcomes are symmetric about `T·ln(1 + r)`.
- **Fractional horizons** (the spec's checks use 9.5 years): the last step's drift is scaled by the
  part-year and its shock by its square root, so variance stays additive.
- **The book is priced live** (it is the Allocation tab's snapshot), so the £ figures move with the
  market during the day. The scenarios never do.

The four specified sanity checks are tests in `OutlookEngineTest`: a 5.15% bond for 9.5 years is
~£161k in every scenario, 4% cash ~£145k, UK equities median ~£186k with P10 in £105–110k, and every
class's median is `(1 + r)^T`.

## The mapping is derived, never listed

`ClassMapper.defaultFor` decides each holding's split from what the app already knows about it, in
this order:

1. **What the wrapper is** — `Instruments.assetClassOf`: a cash equivalent (CSH2, IB01) is Cash, a
   bullion ETC is Gold, a gilt ETF is the Gilt fund. Individual gilts never reach the mapper.
2. **Tech** — the AI/Tech share `SectorClassifier` already computes for the Allocation tab
   (Technology sector + the named AI/Tech businesses filed elsewhere). **Tech is the only slice
   carved out of a mixed fund**: a regional class's assumptions already describe that region's own
   healthcare and property companies, so carving those out too would count them twice.
3. **Healthcare / REITs** for holdings that *are* healthcare or property — a majority of the
   position in that sector, stock or fund.
4. **Region** — a stock by Yahoo's country (MSCI developed / emerging lists); a fund by the
   countries of its named top holdings, split in their proportions, when those cover at least 25%
   of it. Yahoo publishes no country mix for funds. A stock with no country but a pound listing is
   UK (the closed-end trusts).

**Unresolved is unmapped, never defaulted.** A fund whose named holdings cover too little, a stock
with no country or one on neither list, and anything not yet fetched carries a reason, is left out
of *both* portfolios and is named in the panel's strip until the user maps it. A quiet fallback to
some class would be wrong with nothing on screen to say so. Unfetched symbols are handed to the
shared `FundamentalsWarmer`, as the sector block does.

**An override is a declaration** (`OutlookMappingRepository`, table `outlook_class_mapping`). It
replaces the default until reset, is validated to sum to 100% (±0.5, then normalised), and is in
`BackupService.TABLES` because nothing re-derives it. Only overrides are stored — the default is
recomputed on every read so it follows the look-through as funds change. Gilts and cash balances
cannot be overridden: they are what they are.

## Moves sell holdings, never slices

`Move` takes £X from a holding, or from a class **in proportion to each holding's exposure to it**,
into a class, cash, or a bond (a typed yield and maturity — default the horizon — or any gilt HL
prices, at its published gross redemption yield). A holding is sold pro rata across all its
classes, because that is the only trade there is: £10k "from Tech" that partly comes from a
Nasdaq fund takes the fund's non-tech share with it, so Tech falls by a little less than £10k. The
exposure table shows before, after and the change, and the panel lists what was sold. Debiting
exactly £X of Tech and nothing else would describe a portfolio no trade produces.

An overdrawn cash box is negative Cash exposure. It counts against what a class holds (the limit is
the net), but nothing is sold from it, so the proportions are of the positive holdings only.
Dividing by the net instead sold more than the amount, and the book after the move came out
smaller by the overdraft. A move buys exactly what it sold, so "Value today" never differs.

## Results

Per book, at the horizon, in pounds and in today's money (divided by `(1 + inflation)^T`): median,
average, best and worst 1-in-10, the chance of ending below today's value grown at the hurdle,
the **pure-growth score** `exp(mean ln W)` and the **moderate-risk score** `1/mean(1/W)` — the
certainty equivalents for log and for relative-risk-aversion-2 utility. If any scenario ends at or
below zero (only possible with a short) both scores are **null, never 0**. The panel always prints
the set, horizon, cash rate, inflation, hurdle and scenario count beside the results, and says that
single shares are modelled as their class, so stock-specific risk is not in the numbers.

**Left out, and said so** — an unpriced holding, a gilt HL has no yield or date for, an unmapped
holding: all dropped from both books and listed by name with the reason. A setting or move the
service cannot run comes back as `error` on an otherwise complete report (the mapping table still
renders); only the two override writes throw.

**Non-sterling cash earns the sterling cash rate with no currency risk** — the USD and EUR cash
boxes and IB01 (a dollar T-bill fund). The reasons on those rows say so; it is the one place
exchange-rate risk drops out of the model.

## Not in phase 1 — where each would go

- **Editable assumption sets, several side by side**: sets become rows rather than the three
  constants; the shocks already do not depend on the set, so side-by-side sets will share
  scenarios. `MAX_BOOKS` is 4 for that reason.
- **An AI-cycle regime for the first 10 years** (boom / base / bust): one regime draw per scenario
  from the pair's own stream, shifting the drifts — the stream discipline above keeps it repeatable.
- **Withdrawals**: the engine already steps year by year per scenario, so a yearly withdrawal taken
  pro rata from every class fits in the step loop.
- **"£100k in each class"**: ten one-class books through the same run.
