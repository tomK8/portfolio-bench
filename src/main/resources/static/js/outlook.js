/*
 * Outlook tab (Risk group): a Monte Carlo of the book over the next N years, and one what-if move
 * evaluated on the same scenarios. GET /outlook returns everything the panel shows — results, the
 * holdings and their class mapping, the option lists — so one fetch renders the whole panel and a
 * Run is the same fetch with the form's values.
 *
 * The pure half (formatting, option lists, the result rows, the query string) is DOM-free and
 * exported for node (src/test/js/outlook.test.mjs). The DOM half is Outlook.setup(deps), called by
 * dashboard.js's activatePanel with the panel helpers it owns — panelLoadFailed, clearPanelError,
 * bindOnce, escapeHtml — so this file follows the same loader rules as every other panel.
 */
(function (root, factory) {
    var api = factory();
    if (typeof module !== 'undefined' && module.exports) module.exports = api;   // node / require
    else root.Outlook = api;                                                      // browser global
})(typeof self !== 'undefined' ? self : this, function () {
    'use strict';

    var PANEL = 'panel-outlook';

    // ---- pure helpers -------------------------------------------------------------------------

    /**
     * Pounds at the precision the simulation supports. Outcomes move by ~0.1–0.2% between seeds,
     * so a six-figure result is shown to the £1,000 and anything smaller to the £100 — printing
     * pence would claim a precision 200,000 scenarios do not have.
     */
    function money(v) {
        if (v == null || !isFinite(v)) return '—';
        var a = Math.abs(v);
        var step = a >= 100000 ? 1000 : (a >= 1000 ? 100 : 1);
        var r = Math.round(a / step) * step;
        return (v < 0 && r !== 0 ? '−' : '') + '£' + r.toLocaleString('en-GB');
    }

    function signedMoney(v) {
        if (v == null || !isFinite(v)) return '—';
        var s = money(Math.abs(v));
        if (s === '£0') return '£0';
        return (v > 0 ? '+' : '−') + s;
    }

    function pct(v, dp) {
        if (v == null || !isFinite(v)) return '—';
        return (v * 100).toFixed(dp == null ? 1 : dp) + '%';
    }

    /** A rate already in percent: "4%", "6.75%". */
    function ratePct(v) {
        if (v == null || !isFinite(v)) return '—';
        return String(+(+v).toFixed(2)) + '%';
    }

    /** "Tech 69% · US equal-weight 31%" in class order; "—" for an empty split. */
    function splitText(weights, classes) {
        if (!weights) return '—';
        var parts = [];
        (classes || []).forEach(function (c) {
            var w = weights[c.name];
            if (w != null && w > 0.0005) parts.push(c.label + ' ' + Math.round(w * 100) + '%');
        });
        return parts.length ? parts.join(' · ') : '—';
    }

    /**
     * The query string for a run. Move parameters go only when an amount has been typed: the
     * selects always hold *something*, so their values alone cannot mean "the user asked".
     */
    function buildQuery(st) {
        var p = [];
        function add(k, v) {
            if (v == null) return;
            var s = String(v).trim();
            if (s !== '') p.push(encodeURIComponent(k) + '=' + encodeURIComponent(s));
        }
        add('set', st.set);
        add('horizon', st.horizon);
        add('cashRate', st.cashRate);
        add('inflation', st.inflation);
        add('hurdle', st.hurdle);
        if (st.amount != null && String(st.amount).trim() !== '') {
            add('amount', st.amount);
            add('from', st.from);
            add('to', st.to);
            if (st.to === 'bond') {
                add('bondYield', st.bondYield);
                add('bondMaturity', st.bondMaturity);
            }
        }
        return p.join('&');
    }

    /** Simulated holdings: the ones a move can be taken from. */
    var SIMULATED = { DEFAULT: true, OVERRIDE: true, BOND: true, CASH: true };

    /** Option groups for "from": classes held, then holdings — each with today's value. */
    function fromOptions(report) {
        var groups = [];
        var classes = (report.exposures || []).filter(function (e) {
            return e.key !== 'BONDS_HELD' && e.currentGbp > 0.5;
        }).map(function (e) {
            return { value: 'class:' + e.key, label: e.label + ' — ' + money(e.currentGbp) };
        });
        if (classes.length) groups.push({ label: 'A class (sold pro rata from its holdings)', options: classes });
        var holdings = (report.holdings || []).filter(function (h) {
            return SIMULATED[h.kind] && h.gbp > 0.5;
        }).map(function (h) {
            return { value: 'holding:' + h.id, label: h.label + ' — ' + money(h.gbp) };
        });
        if (holdings.length) groups.push({ label: 'A holding', options: holdings });
        return groups;
    }

    /** Option groups for "to": every class, then a bond at a typed yield or any gilt HL prices. */
    function toOptions(report) {
        var classes = (report.classes || []).map(function (c) {
            return { value: 'class:' + c.name, label: c.label };
        });
        var bonds = [{ value: 'bond', label: 'A bond at a yield I enter…' }].concat(
            (report.gilts || []).map(function (g) {
                return { value: 'gilt:' + g.symbol,
                         label: g.symbol + ' — ' + ratePct(g.yieldPct) + ', matures ' + g.maturityLabel };
            }));
        return [
            { label: 'A class', options: classes },
            { label: 'A bond held to maturity', options: bonds }
        ];
    }

    /**
     * The results table as data. {@code better} says which direction of the difference is good:
     * higher for every pound figure, lower for the chance of missing the hurdle.
     */
    function resultRows(report, basis) {
        var cur = report.current;
        if (!cur) return [];
        var chg = report.changed;
        var real = basis === 'real';
        function stats(o) { return o ? (real ? o.real : o.nominal) : null; }
        function deflate(o, v) { return o && v != null ? (real ? v / o.deflator : v) : null; }
        var a = stats(cur);
        var b = stats(chg);
        var hurdleRate = report.settings ? ratePct(report.settings.hurdlePct) : '';
        var rows = [
            { key: 'start', label: 'Value today', cur: cur.startGbp, chg: chg ? chg.startGbp : null, money: true, better: 0 },
            { key: 'median', label: 'Median — half of outcomes end above it', cur: a.median, chg: b && b.median, money: true, better: 1 },
            { key: 'mean', label: 'Average', cur: a.mean, chg: b && b.mean, money: true, better: 1 },
            { key: 'p90', label: 'Best 1 in 10 (90th percentile)', cur: a.p90, chg: b && b.p90, money: true, better: 1 },
            { key: 'p10', label: 'Worst 1 in 10 (10th percentile)', cur: a.p10, chg: b && b.p10, money: true, better: 1 },
            { key: 'hurdle',
              label: 'Chance of ending below ' + money(deflate(cur, cur.hurdleGbp)) +
                     ' — today\'s value grown at ' + hurdleRate + ' a year',
              cur: cur.pBelowHurdle, chg: chg ? chg.pBelowHurdle : null, money: false, better: -1 },
            { key: 'pure', label: 'Pure-growth score', cur: a.pureGrowth, chg: b && b.pureGrowth, money: true, better: 1 },
            { key: 'moderate', label: 'Moderate-risk score', cur: a.moderateRisk, chg: b && b.moderateRisk, money: true, better: 1 }
        ];
        rows.forEach(function (r) {
            if (r.chg === undefined) r.chg = null;
            r.diff = (chg && r.cur != null && r.chg != null) ? r.chg - r.cur : null;
            r.tone = (r.diff == null || r.better === 0 || Math.abs(r.diff) < (r.money ? 0.5 : 0.0005)) ? ''
                : ((r.diff > 0) === (r.better > 0) ? 'up' : 'down');
        });
        return rows;
    }

    function formatCell(row, v) {
        return row.money ? money(v) : pct(v, 1);
    }

    function formatDiff(row) {
        if (row.diff == null) return '—';
        if (row.money) return signedMoney(row.diff);
        var pts = row.diff * 100;
        if (Math.abs(pts) < 0.05) return '0.0 pts';
        return (pts > 0 ? '+' : '−') + Math.abs(pts).toFixed(1) + ' pts';
    }

    /** The largest {@code max} sales by name, then the rest as one figure. */
    function salesText(sales, max) {
        var shown = sales.slice(0, max).map(function (x) { return x.label + ' ' + money(x.gbp); });
        var rest = sales.slice(max);
        if (rest.length) {
            var sum = rest.reduce(function (a, x) { return a + x.gbp; }, 0);
            shown.push('and ' + rest.length + ' smaller (' + money(sum) + ' between them)');
        }
        return shown.join(' · ');
    }

    /** What the run used, for the line beside the results. */
    function usedText(report) {
        var s = report.settings;
        if (!s) return '';
        return s.setLabel + ' assumptions · ' + (+s.horizonYears) + ' years · cash ' + ratePct(s.cashRatePct) +
            ' · inflation ' + ratePct(s.inflationPct) + ' · hurdle ' + ratePct(s.hurdlePct) + ' a year · ' +
            s.scenarios.toLocaleString('en-GB') + ' scenarios' + (report.asOf ? ' · book as of ' + report.asOf : '');
    }

    /** Percent per class from an editor's inputs, and their total. Blank and junk count as 0. */
    function editorShares(values) {
        var shares = {};
        var total = 0;
        Object.keys(values).forEach(function (k) {
            var v = parseFloat(values[k]);
            if (isFinite(v) && v !== 0) {
                shares[k] = v;
                total += v;
            }
        });
        return { shares: shares, total: Math.round(total * 10) / 10 };
    }

    // ---- DOM ----------------------------------------------------------------------------------

    var deps = null;
    var loaded = false;
    var bound = false;
    var report = null;
    var basis = 'nominal';
    var fanChart = null;
    var editing = null;

    function $(id) { return document.getElementById(id); }

    function esc(s) { return deps.escapeHtml(s); }

    function setup(d) {
        if (d) deps = d;
        bindControls();
        if (loaded) return;
        loaded = true;
        deps.clearPanelError(PANEL);
        $('ol-status').textContent = 'Simulating…';
        fetchReport('')
            .then(function (r) {
                render(r, true);
            })
            .catch(function (err) {
                loaded = false;
                $('ol-status').textContent = '';
                deps.panelLoadFailed(PANEL, err, function () { setup(); });
            });
    }

    function fetchReport(query) {
        return fetch('/outlook' + (query ? '?' + query : ''))
            .then(function (r) {
                if (!r.ok) return r.text().then(function (t) { throw new Error(t || ('HTTP ' + r.status)); });
                return r.json();
            });
    }

    /** A Run: the same fetch with the form's values. Failure is reported in place, not as a reload. */
    function run() {
        var status = $('ol-status');
        status.textContent = 'Simulating…';
        $('ol-run').disabled = true;
        return fetchReport(buildQuery(formState()))
            .then(function (r) { render(r, false); })
            .catch(function (err) { status.textContent = 'Error: ' + (err && err.message || err); })
            .then(function () { $('ol-run').disabled = false; });
    }

    function formState() {
        return {
            set: $('ol-set').value,
            horizon: $('ol-horizon').value,
            cashRate: $('ol-cash').value,
            inflation: $('ol-inflation').value,
            hurdle: $('ol-hurdle').value,
            amount: $('ol-amount').value,
            from: $('ol-from').value,
            to: $('ol-to').value,
            bondYield: $('ol-bond-yield').value,
            bondMaturity: $('ol-bond-maturity').value
        };
    }

    function bindControls() {
        if (bound) return;
        bound = true;
        deps.bindOnce($('ol-form'), 'submit', function (e) {
            e.preventDefault();
            run();
        });
        deps.bindOnce($('ol-clear'), 'click', function () {
            $('ol-amount').value = '';
            $('ol-from').value = '';
            $('ol-to').value = '';
            $('ol-bond-yield').value = '';
            $('ol-bond-maturity').value = '';
            toggleBondFields();
            run();
        });
        deps.bindOnce($('ol-to'), 'change', toggleBondFields);
        deps.bindOnce($('ol-basis'), 'click', function (e) {
            var b = e.target.closest('button[data-basis]');
            if (!b) return;
            basis = b.getAttribute('data-basis');
            $('ol-basis').querySelectorAll('button').forEach(function (x) {
                x.classList.toggle('active', x === b);
            });
            if (report) renderResults();
        });
        deps.bindOnce($('ol-set'), 'change', function () {
            if (report) renderAssumptions();
        });
        deps.bindOnce($('ol-mapping'), 'click', onMappingClick);
        deps.bindOnce($('ol-mapping'), 'input', onEditorInput);
    }

    function toggleBondFields() {
        $('ol-bond-fields').hidden = $('ol-to').value !== 'bond';
    }

    function render(r, initial) {
        report = r;
        $('ol-status').textContent = '';
        if (initial && r.settings) {
            $('ol-horizon').value = r.settings.horizonYears;
            $('ol-cash').value = r.settings.cashRatePct;
            $('ol-inflation').value = r.settings.inflationPct;
            $('ol-hurdle').value = r.settings.hurdlePct;
        }
        fillSelect($('ol-set'), [{ label: null, options: (r.sets || []).map(function (s) {
            return { value: s.id, label: s.label };
        }) }], r.settings ? r.settings.setId : null, false);
        fillSelect($('ol-from'), fromOptions(r), null, true);
        fillSelect($('ol-to'), toOptions(r), null, true);
        toggleBondFields();

        notice($('ol-error'), r.error ? '<h4>Not run</h4>' + esc(r.error) : null);
        notice($('ol-warnings'), (r.warnings || []).length
            ? '<ul>' + r.warnings.map(function (w) { return '<li>' + esc(w) + '</li>'; }).join('') + '</ul>' : null);
        var ex = r.excluded || [];
        notice($('ol-excluded'), ex.length
            ? '<h4>Left out of both portfolios</h4><ul>' + ex.map(function (x) {
                return '<li><code>' + esc(x.label) + '</code>' + (x.gbp != null ? ' (' + money(x.gbp) + ')' : '') +
                    ' — ' + esc(x.reason) + '</li>';
            }).join('') + '</ul>' +
            (ex.some(function (x) { return /^Not mapped/.test(x.reason); })
                ? '<p style="margin:0.4rem 0 0">Map them under <b>What each holding is modelled as</b> below.</p>' : '')
            : null);

        renderResults();
        renderMapping();
        renderAssumptions();
    }

    function notice(el, html) {
        el.hidden = !html;
        el.innerHTML = html || '';
    }

    /** Rebuilds a select's options, keeping the current choice when it still exists. */
    function fillSelect(sel, groups, preferred, withBlank) {
        var keep = preferred != null ? preferred : sel.value;
        var html = withBlank ? '<option value="">— choose —</option>' : '';
        groups.forEach(function (g) {
            var opts = g.options.map(function (o) {
                return '<option value="' + esc(o.value) + '">' + esc(o.label) + '</option>';
            }).join('');
            html += g.label ? '<optgroup label="' + esc(g.label) + '">' + opts + '</optgroup>' : opts;
        });
        sel.innerHTML = html;
        if (keep != null && Array.prototype.some.call(sel.options, function (o) { return o.value === keep; })) {
            sel.value = keep;
        }
    }

    function renderResults() {
        var r = report;
        $('ol-used').textContent = usedText(r);
        var box = $('ol-results');
        var rows = resultRows(r, basis);
        if (!rows.length) {
            box.innerHTML = '';
            renderFan();
            $('ol-exposures').innerHTML = '';
            return;
        }
        var moved = !!r.changed;
        var html = '<div class="ol-results"><table class="swing-tbl"><thead><tr><th class="lbl">' +
            (basis === 'real' ? 'In today\'s money' : 'In pounds') + ' after ' + (+r.settings.horizonYears) +
            ' years</th><th>The book now</th>' +
            (moved ? '<th>After the move</th><th>Difference</th>' : '') + '</tr></thead><tbody>';
        rows.forEach(function (row) {
            html += '<tr><td class="lbl">' + esc(row.label) + '</td><td>' + formatCell(row, row.cur) + '</td>' +
                (moved ? '<td>' + formatCell(row, row.chg) + '</td><td class="' + row.tone + '">' +
                    formatDiff(row) + '</td>' : '') + '</tr>';
        });
        html += '</tbody></table>';
        if (moved) html += '<p class="ol-explain"><b>' + esc(r.move.description) + '.</b></p>';
        html += '<p class="ol-explain"><b>Pure-growth score:</b> the sure amount that would be worth the same as ' +
            'this spread of outcomes to someone for whom a doubling and a halving cancel out.</p>' +
            '<p class="ol-explain"><b>Moderate-risk score:</b> the same, for someone to whom a halving hurts ' +
            'twice as much as a doubling helps. Both sit below the average because a bad outcome weighs more than ' +
            'a good one of the same size.</p>' +
            '<p class="ol-explain">Individual shares are modelled as their asset class, so <b>stock-specific risk ' +
            'is not in these numbers</b>' + (r.singleStockGbp > 0 && r.simulatedGbp > 0
                ? ' — single shares are ' + pct(r.singleStockGbp / r.simulatedGbp, 0) + ' of what is simulated'
                : '') + '.</p>';
        if (basis === 'real') {
            html += '<p class="ol-explain">Today\'s money: each figure divided by (1 + inflation)<sup>years</sup>.</p>';
        }
        html += '</div>';
        box.innerHTML = html;
        renderFan();
        renderExposures();
    }

    function fanSeries(outcome, key) {
        return outcome.fan.map(function (p) {
            return { x: p.years, y: basis === 'real' ? p[key] / p.deflator : p[key] };
        });
    }

    function renderFan() {
        var canvas = $('ol-fan');
        if (fanChart) { fanChart.destroy(); fanChart = null; }
        var r = report;
        canvas.parentElement.hidden = !(r && r.current);
        if (!r || !r.current || typeof Chart === 'undefined') return;
        var blue = '#1f77b4';
        var orange = '#ff7f0e';
        var sets = [
            { label: 'Now: 10th–90th percentile', data: fanSeries(r.current, 'p90'), borderWidth: 0,
              backgroundColor: 'rgba(31, 119, 180, 0.16)', fill: '+1', pointRadius: 0 },
            { label: 'Now: 10th percentile', data: fanSeries(r.current, 'p10'), borderWidth: 0,
              pointRadius: 0, fill: false, hideInLegend: true },
            { label: 'Now: median', data: fanSeries(r.current, 'median'), borderColor: blue,
              backgroundColor: blue, borderWidth: 2, pointRadius: 2, fill: false }
        ];
        if (r.changed) {
            sets.push(
                { label: 'After the move: median', data: fanSeries(r.changed, 'median'), borderColor: orange,
                  backgroundColor: orange, borderWidth: 2, borderDash: [6, 4], pointRadius: 2, fill: false },
                { label: 'After the move: 10th and 90th percentiles', data: fanSeries(r.changed, 'p10'),
                  borderColor: orange, borderWidth: 1, borderDash: [2, 3], pointRadius: 0, fill: false },
                { label: 'After the move: 90th percentile', data: fanSeries(r.changed, 'p90'),
                  borderColor: orange, borderWidth: 1, borderDash: [2, 3], pointRadius: 0, fill: false,
                  hideInLegend: true });
        }
        fanChart = new Chart(canvas.getContext('2d'), {
            type: 'line',
            data: { datasets: sets },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                interaction: { mode: 'index', intersect: false },
                scales: {
                    x: { type: 'linear', min: 0, title: { display: true, text: 'Years from now' } },
                    y: { title: { display: true, text: basis === 'real' ? 'Value in today\'s money' : 'Value (£)' },
                         ticks: { callback: function (v) { return money(v); } } }
                },
                plugins: {
                    legend: { position: 'bottom',
                              labels: { filter: function (item, data) {
                                  return !data.datasets[item.datasetIndex].hideInLegend;
                              } } },
                    tooltip: { callbacks: {
                        title: function (items) { return items.length ? 'After ' + (+items[0].parsed.x) + ' years' : ''; },
                        label: function (ctx) { return ctx.dataset.label + ': ' + money(ctx.parsed.y); }
                    } }
                }
            }
        });
    }

    function renderExposures() {
        var r = report;
        var moved = !!r.changed;
        var total = 0;
        var totalAfter = 0;
        (r.exposures || []).forEach(function (e) {
            total += e.currentGbp;
            if (e.changedGbp != null) totalAfter += e.changedGbp;
        });
        var html = '<h4 class="ol-sub">What the book holds, by class' + (moved ? ', before and after' : '') + '</h4>' +
            '<table class="swing-tbl"><thead><tr><th class="lbl">Class</th><th>Now</th><th>%</th>' +
            (moved ? '<th>After</th><th>%</th><th>Change</th>' : '') + '</tr></thead><tbody>';
        (r.exposures || []).forEach(function (e) {
            html += '<tr><td class="lbl">' + esc(e.label) + '</td><td>' + money(e.currentGbp) + '</td><td>' +
                pct(total ? e.currentGbp / total : null, 1) + '</td>';
            if (moved) {
                var d = e.changedGbp - e.currentGbp;
                html += '<td>' + money(e.changedGbp) + '</td><td>' + pct(totalAfter ? e.changedGbp / totalAfter : null, 1) +
                    '</td><td>' + (Math.abs(d) < 0.5 ? '—' : signedMoney(d)) + '</td>';
            }
            html += '</tr>';
        });
        html += '</tbody></table>';
        if (moved && r.move.sales && r.move.sales.length) {
            html += '<p class="ol-explain">Sold to fund it: ' + esc(salesText(r.move.sales, 10)) +
                '. A holding is sold across all its classes — a fund cannot be sold by the slice.</p>';
        }
        $('ol-exposures').innerHTML = html;
    }

    var KIND_ORDER = { UNMAPPED: 0, BOND_NO_YIELD: 1 };

    function renderMapping() {
        var r = report;
        var rows = (r.holdings || []).slice().sort(function (a, b) {
            var ka = KIND_ORDER[a.kind] != null ? KIND_ORDER[a.kind] : 9;
            var kb = KIND_ORDER[b.kind] != null ? KIND_ORDER[b.kind] : 9;
            return ka - kb || b.gbp - a.gbp;
        });
        var unmapped = rows.filter(function (h) { return h.kind === 'UNMAPPED'; }).length;
        var overrides = rows.filter(function (h) { return h.kind === 'OVERRIDE'; }).length;
        $('ol-mapping-count').textContent = '(' + rows.length + ' holdings' +
            (unmapped ? ', ' + unmapped + ' need a mapping' : '') +
            (overrides ? ', ' + overrides + ' mapped by you' : '') + ')';
        if (unmapped) $('ol-mapping-details').open = true;

        var html = '<p class="ol-explain">The default for each holding is derived, not listed: wrappers by what ' +
            'they are (cash funds, bullion, gilt funds), then the Tech share from the Allocation tab\'s AI/Tech ' +
            'look-through, then healthcare and property holdings, then the rest by country. Only Tech is carved ' +
            'out of a mixed fund. Your own split replaces the default until you reset it.</p>' +
            '<table class="swing-tbl"><thead><tr><th class="lbl">Holding</th><th>Value</th>' +
            '<th class="lbl">Modelled as</th><th class="lbl">Why</th><th></th></tr></thead><tbody>';
        rows.forEach(function (h) {
            var split = h.kind === 'BOND' ? 'Bond held to maturity'
                : h.kind === 'BOND_NO_YIELD' ? '— left out'
                : h.kind === 'UNMAPPED' ? '— needs a mapping' : splitText(h.weights, r.classes);
            var why = h.reason;
            if (h.kind === 'OVERRIDE') {
                why = 'Your mapping. Default: ' + splitText(h.defaultWeights, r.classes) + ' — ' + h.defaultReason;
            }
            var actions = '';
            if (h.editable) {
                actions = '<button type="button" class="link-btn" data-edit="' + esc(h.id) + '">' +
                    (h.kind === 'UNMAPPED' ? 'Map it' : 'Edit') + '</button>';
                if (h.kind === 'OVERRIDE') {
                    actions += ' <button type="button" class="link-btn" data-reset="' + esc(h.id) + '">Reset</button>';
                }
            }
            var cls = h.kind === 'UNMAPPED' || h.kind === 'BOND_NO_YIELD' ? 'ol-unmapped'
                : h.kind === 'OVERRIDE' ? 'ol-override' : '';
            html += '<tr class="' + cls + '"><td class="lbl"><code>' + esc(h.label) + '</code></td><td>' +
                money(h.gbp) + '</td><td class="lbl split">' + esc(split) + '</td><td class="why">' + esc(why) +
                '</td><td class="lbl">' + actions + '</td></tr>';
            if (editing === h.id) html += editorRow(h, r.classes);
        });
        html += '</tbody></table>';
        $('ol-mapping').innerHTML = html;
    }

    function editorRow(h, classes) {
        var start = h.kind === 'UNMAPPED' ? h.defaultWeights : h.weights;
        var inputs = classes.map(function (c) {
            var w = start && start[c.name] != null ? Math.round(start[c.name] * 1000) / 10 : '';
            return '<label>' + esc(c.label) + ' <input type="number" min="0" max="100" step="1" data-cls="' +
                esc(c.name) + '" value="' + w + '"> %</label>';
        }).join('');
        return '<tr class="ol-editor"><td colspan="5"><div class="ol-edit" data-symbol="' + esc(h.id) + '">' + inputs +
            '<span class="ol-edit-total muted"></span>' +
            '<button type="button" data-save="' + esc(h.id) + '">Save</button>' +
            '<button type="button" class="link-btn" data-cancel="1">Cancel</button>' +
            '<span class="ol-edit-msg"></span></div></td></tr>';
    }

    function editorValues(box) {
        var values = {};
        box.querySelectorAll('input[data-cls]').forEach(function (i) { values[i.getAttribute('data-cls')] = i.value; });
        return editorShares(values);
    }

    function onEditorInput(e) {
        var box = e.target.closest('.ol-edit');
        if (!box) return;
        var t = editorValues(box).total;
        box.querySelector('.ol-edit-total').textContent = 'Total ' + t + '%' + (Math.abs(t - 100) > 0.5 ? ' (needs 100%)' : '');
    }

    function onMappingClick(e) {
        var b = e.target.closest('button');
        if (!b) return;
        if (b.hasAttribute('data-edit')) {
            editing = b.getAttribute('data-edit');
            renderMapping();
            var box = $('ol-mapping').querySelector('.ol-edit');
            if (box) onEditorInput({ target: box.querySelector('input') || box });
        } else if (b.hasAttribute('data-cancel')) {
            editing = null;
            renderMapping();
        } else if (b.hasAttribute('data-save')) {
            var box2 = b.closest('.ol-edit');
            var symbol = box2.getAttribute('data-symbol');
            var msg = box2.querySelector('.ol-edit-msg');
            msg.textContent = 'Saving…';
            fetch('/outlook/mapping', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ symbol: symbol, shares: editorValues(box2).shares })
            }).then(function (r) {
                if (!r.ok) return r.text().then(function (t) { throw new Error(t || ('HTTP ' + r.status)); });
                editing = null;
                return run();
            }).catch(function (err) {
                msg.textContent = (err && err.message) || String(err);
            });
        } else if (b.hasAttribute('data-reset')) {
            var sym = b.getAttribute('data-reset');
            fetch('/outlook/mapping?symbol=' + encodeURIComponent(sym), { method: 'DELETE' })
                .then(function (r) {
                    if (!r.ok) return r.text().then(function (t) { throw new Error(t || ('HTTP ' + r.status)); });
                    return run();
                })
                .catch(function (err) { $('ol-status').textContent = 'Error: ' + ((err && err.message) || err); });
        }
    }

    function renderAssumptions() {
        var r = report;
        var id = $('ol-set').value || (r.settings && r.settings.setId);
        var set = (r.sets || []).filter(function (s) { return s.id === id; })[0];
        if (!set) { $('ol-assumptions').innerHTML = ''; return; }
        var html = '<table class="swing-tbl"><thead><tr><th class="lbl">Class</th><th>Return a year</th>' +
            '<th>Volatility</th></tr></thead><tbody>';
        (r.classes || []).filter(function (c) { return c.market; }).forEach(function (c) {
            html += '<tr><td class="lbl">' + esc(c.label) + '</td><td>' + ratePct(set.returnPct[c.name]) +
                '</td><td>' + ratePct(set.volPct[c.name]) + '</td></tr>';
        });
        html += '</tbody></table>' +
            '<p class="ol-explain"><b>' + esc(set.label) + '.</b> Returns are compound (geometric) growth in sterling ' +
            'before inflation, so a class\'s median after T years is (1 + return)<sup>T</sup>. Volatility is the spread ' +
            '(standard deviation) of a year\'s log return; currency risk on non-sterling assets is inside it, and ' +
            'non-sterling holdings are valued at today\'s exchange rate. The correlations are the same for every set.</p>' +
            '<p class="ol-explain">Each year the ten classes draw one correlated shock from a Student-t with ' +
            (r.settings ? r.settings.tailDof : 5) + ' degrees of freedom — one heaviness for the whole year, so a ' +
            'turbulent year is turbulent for every class — capped at ±' + (r.settings ? r.settings.tailCapSd : 8) +
            ' standard deviations and rescaled to the stated volatility. Without the cap the average and the ' +
            'moderate-risk score have no true value to settle on. Scenarios come in mirrored pairs from a fixed seed, ' +
            'so the same inputs always give the same numbers.</p>';
        $('ol-assumptions').innerHTML = html;
    }

    return {
        PANEL: PANEL,
        money: money,
        signedMoney: signedMoney,
        pct: pct,
        ratePct: ratePct,
        splitText: splitText,
        buildQuery: buildQuery,
        fromOptions: fromOptions,
        toOptions: toOptions,
        resultRows: resultRows,
        formatDiff: formatDiff,
        usedText: usedText,
        salesText: salesText,
        editorShares: editorShares,
        setup: setup
    };
});
