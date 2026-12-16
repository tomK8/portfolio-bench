/*
 * Unit tests for the Outlook panel's pure helpers.
 * Run: node --test src/test/js/outlook.test.mjs   (needs only node ≥ 18 — no deps)
 */
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const require = createRequire(import.meta.url);
const O = require(path.resolve(here, '../../main/resources/static/js/outlook.js'));

const CLASSES = [
    { name: 'TECH', label: 'Tech', market: true },
    { name: 'US_EQUAL_WEIGHT', label: 'US equal-weight', market: true },
    { name: 'CASH', label: 'Cash', market: false }
];

function report(withMove) {
    const stats = (m) => ({ median: 200000 * m, mean: 220000 * m, p10: 120000 * m, p90: 330000 * m,
                            pureGrowth: 190000 * m, moderateRisk: 175000 * m });
    const outcome = (m, p) => ({ startGbp: 100000, hurdleGbp: 162889.46, pBelowHurdle: p, deflator: 2,
                                 nominal: stats(m), real: stats(m / 2), fan: [] });
    return {
        asOf: '2026-12-16',
        settings: { setId: 'consensus', setLabel: 'Consensus', horizonYears: 10, cashRatePct: 4,
                    inflationPct: 3, hurdlePct: 5, scenarios: 200000, tailDof: 5, tailCapSd: 8 },
        classes: CLASSES,
        gilts: [{ symbol: 'GILT 4.25% 2034', yieldPct: 4.53, maturity: '2034-06-07', maturityLabel: '7 Jun 2034' }],
        holdings: [
            { id: 'EQQQ', label: 'EQQQ', gbp: 50000, kind: 'DEFAULT' },
            { id: 'MCTS', label: 'MCTS', gbp: 3000, kind: 'UNMAPPED' },
            { id: 'GILT 4.5% 2028', label: 'GILT 4.5% 2028', gbp: 40000, kind: 'BOND' },
            { id: 'cash:II|GBP', label: 'II · GBP cash', gbp: 7000, kind: 'CASH' }
        ],
        exposures: [
            { key: 'TECH', label: 'Tech', currentGbp: 35000, changedGbp: withMove ? 25000 : null },
            { key: 'US_EQUAL_WEIGHT', label: 'US equal-weight', currentGbp: 15000, changedGbp: withMove ? 15000 : null },
            { key: 'GOLD', label: 'Gold', currentGbp: 0, changedGbp: withMove ? 10000 : null },
            { key: 'BONDS_HELD', label: 'Bonds held to maturity', currentGbp: 40000, changedGbp: withMove ? 40000 : null }
        ],
        current: outcome(1, 0.30),
        changed: withMove ? outcome(0.95, 0.25) : null,
        move: withMove ? { description: 'Move £10,000 from Tech to Gold', sales: [] } : null
    };
}

test('money rounds to what the simulation can support', () => {
    assert.equal(O.money(2104321), '£2,104,000');
    assert.equal(O.money(161134.35), '£161,000');
    assert.equal(O.money(45678.9), '£45,700');
    assert.equal(O.money(512.4), '£512');
    assert.equal(O.money(-2500), '−£2,500');
    assert.equal(O.money(null), '—');
    assert.equal(O.money(NaN), '—');
    assert.equal(O.signedMoney(12345), '+£12,300');
    assert.equal(O.signedMoney(-12345), '−£12,300');
    assert.equal(O.signedMoney(0.2), '£0');
    assert.equal(O.signedMoney(undefined), '—');
});

test('percentages and rates', () => {
    assert.equal(O.pct(0.2346), '23.5%');
    assert.equal(O.pct(0.2346, 0), '23%');
    assert.equal(O.pct(null), '—');
    assert.equal(O.ratePct(6.75), '6.75%');
    assert.equal(O.ratePct(4), '4%');
    assert.equal(O.ratePct(4.000000001), '4%');
    assert.equal(O.ratePct(undefined), '—');
});

test('a split reads in class order and skips crumbs', () => {
    assert.equal(O.splitText({ US_EQUAL_WEIGHT: 0.31, TECH: 0.69 }, CLASSES), 'Tech 69% · US equal-weight 31%');
    assert.equal(O.splitText({ TECH: 0.0001, CASH: 0.9999 }, CLASSES), 'Cash 100%');
    assert.equal(O.splitText({}, CLASSES), '—');
    assert.equal(O.splitText(null, CLASSES), '—');
});

test('move parameters are sent only once an amount is typed', () => {
    const base = { set: 'consensus', horizon: '9.5', cashRate: '4', inflation: '3', hurdle: '5',
                   from: 'class:TECH', to: 'class:CASH', amount: '', bondYield: '', bondMaturity: '' };
    assert.equal(O.buildQuery(base), 'set=consensus&horizon=9.5&cashRate=4&inflation=3&hurdle=5');
    assert.equal(O.buildQuery({ ...base, amount: '10000' }),
        'set=consensus&horizon=9.5&cashRate=4&inflation=3&hurdle=5&amount=10000&from=class%3ATECH&to=class%3ACASH');
    // A typed bond's yield and maturity go only with "bond"; a gilt carries its own.
    assert.equal(O.buildQuery({ ...base, amount: '5000', to: 'bond', bondYield: '5.15', bondMaturity: '2036-06-16' }),
        'set=consensus&horizon=9.5&cashRate=4&inflation=3&hurdle=5&amount=5000&from=class%3ATECH&to=bond' +
        '&bondYield=5.15&bondMaturity=2036-06-16');
    assert.equal(O.buildQuery({ ...base, amount: '5000', to: 'gilt:GILT 4.25% 2034', bondYield: '9' }),
        'set=consensus&horizon=9.5&cashRate=4&inflation=3&hurdle=5&amount=5000&from=class%3ATECH' +
        '&to=gilt%3AGILT%204.25%25%202034');
    assert.equal(O.buildQuery({}), '');
});

test('"from" offers held classes and simulated holdings only', () => {
    const groups = O.fromOptions(report(false));
    assert.equal(groups.length, 2);
    assert.deepEqual(groups[0].options.map(o => o.value), ['class:TECH', 'class:US_EQUAL_WEIGHT'],
        'no empty class, and bonds are reached as holdings, not as a class');
    assert.deepEqual(groups[1].options.map(o => o.value),
        ['holding:EQQQ', 'holding:GILT 4.5% 2028', 'holding:cash:II|GBP'], 'an unmapped holding is not simulated');
    assert.equal(groups[0].options[0].label, 'Tech — £35,000');
    assert.deepEqual(O.fromOptions({}), []);
});

test('"to" offers every class, a typed bond and HL gilts', () => {
    const groups = O.toOptions(report(false));
    assert.deepEqual(groups[0].options.map(o => o.value), ['class:TECH', 'class:US_EQUAL_WEIGHT', 'class:CASH']);
    assert.deepEqual(groups[1].options.map(o => o.value), ['bond', 'gilt:GILT 4.25% 2034']);
    assert.equal(groups[1].options[1].label, 'GILT 4.25% 2034 — 4.53%, matures 7 Jun 2034');
});

test('result rows carry differences and know which direction is better', () => {
    const rows = O.resultRows(report(true), 'nominal');
    const byKey = Object.fromEntries(rows.map(r => [r.key, r]));
    assert.equal(byKey.median.cur, 200000);
    assert.equal(byKey.median.chg, 190000);
    assert.equal(byKey.median.diff, -10000);
    assert.equal(byKey.median.tone, 'down');
    assert.equal(byKey.hurdle.tone, 'up', 'a lower chance of missing the hurdle is better');
    assert.equal(O.formatDiff(byKey.hurdle), '−5.0 pts');
    assert.equal(byKey.start.tone, '', 'today\'s value has no better direction');
    assert.match(byKey.hurdle.label, /below £163,000 — today's value grown at 5% a year/);

    const real = Object.fromEntries(O.resultRows(report(true), 'real').map(r => [r.key, r]));
    assert.equal(real.median.cur, 100000);
    assert.match(real.hurdle.label, /below £81,400/, 'the hurdle is deflated with everything else');
    assert.equal(real.start.cur, 100000, 'today is today in either basis');

    const alone = O.resultRows(report(false), 'nominal');
    assert.ok(alone.every(r => r.diff === null && r.chg === null && r.tone === ''));
    assert.deepEqual(O.resultRows({ current: null }, 'nominal'), []);
});

test('a missing score stays missing', () => {
    const r = report(true);
    r.current.nominal.pureGrowth = null;
    const row = O.resultRows(r, 'nominal').find(x => x.key === 'pure');
    assert.equal(row.cur, null);
    assert.equal(row.diff, null);
    assert.equal(O.formatDiff(row), '—');
});

test('the settings line names everything the run used', () => {
    assert.equal(O.usedText(report(false)),
        'Consensus assumptions · 10 years · cash 4% · inflation 3% · hurdle 5% a year · 200,000 scenarios · ' +
        'book as of 2026-12-16');
    assert.equal(O.usedText({}), '');
});

test('editor shares ignore blanks and total to one decimal', () => {
    assert.deepEqual(O.editorShares({ TECH: '69', US_EQUAL_WEIGHT: '31', CASH: '' }),
        { shares: { TECH: 69, US_EQUAL_WEIGHT: 31 }, total: 100 });
    assert.deepEqual(O.editorShares({ TECH: 'abc', GOLD: '33.33', CASH: '33.33' }),
        { shares: { GOLD: 33.33, CASH: 33.33 }, total: 66.7 });
});

test('the sales list names the largest and sums the rest', () => {
    const sales = [{ label: 'EQQQ', gbp: 16600 }, { label: 'MSFT', gbp: 7700 }, { label: 'NFLX', gbp: 251 },
                   { label: 'AMAT', gbp: 311 }];
    assert.equal(O.salesText(sales, 2), 'EQQQ £16,600 · MSFT £7,700 · and 2 smaller (£562 between them)');
    assert.equal(O.salesText(sales.slice(0, 1), 10), 'EQQQ £16,600');
});
