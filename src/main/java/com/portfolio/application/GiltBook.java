package com.portfolio.application;

import com.portfolio.domain.model.GiltRef;
import com.portfolio.persistence.KeyValueStore;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The two stored gilt maps, decoded once per request instead of once per row: the identifiers
 * (`gilt_refs`, merged and permanent — ISIN, SEDOL, full maturity date) and the current gross
 * redemption yields (`gilt_yields`, republished every scrape). Both are written by
 * {@link GiltPriceFetchJob} out of the same hourly response the prices come from.
 *
 * <p>Keeping them together is what stops the yield and the maturity date being read by different
 * code with different ideas about what a missing entry means — which is why the Watchlist's gilt
 * popup and the Outlook's bonds held to maturity both read them here. Empty is a valid book — no
 * store configured, or a scrape that has never run — and every lookup through it degrades to null
 * rather than failing a read.
 *
 * @param yields gross redemption yield in percent, as HL publishes it
 */
record GiltBook(Map<String, GiltRef> refs, Map<String, BigDecimal> yields) {

    static GiltBook read(KeyValueStore kv) {
        if (kv == null) return new GiltBook(Map.of(), Map.of());
        Map<String, GiltRef> refs = new LinkedHashMap<>();
        kv.getStringMap(GiltPriceFetchJob.REF_MAP_KEY)
                .forEach((symbol, value) -> refs.put(symbol, GiltRef.fromKv(symbol, value)));
        Map<String, BigDecimal> yields = new LinkedHashMap<>();
        kv.getStringMap(GiltPriceFetchJob.YIELD_MAP_KEY).forEach((symbol, value) -> {
            try {
                yields.put(symbol, new BigDecimal(value.trim()));
            } catch (RuntimeException ignored) {
                // A yield that no longer parses is a yield we don't have.
            }
        });
        return new GiltBook(refs, yields);
    }
}
