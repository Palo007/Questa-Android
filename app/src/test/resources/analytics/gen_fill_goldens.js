// CR-KT-006 parity: golden values for the chart zero-fill, computed with the PWA's REAL
// anFillDays / anBreakdown (Opti 5cab7e9, present at 3581f49).
//
// Usage (from the repo root; Opti is read-only, only `git show` is used):
//   git -C "${OPTI_ROOT:-../Opti}" show 3581f49:app.js > "$TMPDIR/opti_3581f49.js"
//   TZ=Europe/Bratislava node app/src/test/resources/analytics/gen_fill_goldens.js "$TMPDIR/opti_3581f49.js"
//
// It writes fill_goldens.json next to this file. The function bodies are sliced from app.js at
// 3581f49 by line range (the commit is immutable). anRepsSeries is stubbed to return the series
// passed as its first argument, so anBreakdown runs on a known series. The `fixture` part runs
// anFillDays / anBreakdown over the sparse series already in goldens.json (anRepsSeries is
// byte-identical at 7d5d4f3 and 3581f49), so AnalyticsGoldenTest can check the filled breakdown.
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');

process.env.TZ = 'Europe/Bratislava';
if (new Date(2026, 0, 1).getTimezoneOffset() !== -60) { console.error('TZ not applied'); process.exit(2); }
const src = fs.readFileSync(process.argv[2], 'utf8').split('\n');
const lines = (a, b) => src.slice(a - 1, b).join('\n');
if (!src[3956].startsWith('function anFillDays')) { console.error('wrong app.js (want 3581f49)'); process.exit(3); }
const code = [
  lines(3709, 3709), // DAY
  lines(3713, 3713), // localDayKey
  lines(3722, 3722), // nextLocalDay
  lines(3956, 3982), // AN_FILL_MAX_DAYS, anFillDays, anBreakdown
].join('\n');
const ctx = { Date, Math, Object, Number, String, Array, JSON };
ctx.anRepsSeries = (series) => series; // stub: anBreakdown(series, from, to, mode)
vm.createContext(ctx);
vm.runInContext(code + '\n;this.__api={anFillDays,anBreakdown,localDayKey,AN_FILL_MAX_DAYS};', ctx);
const A = ctx.__api;
const clean = (x) => JSON.parse(JSON.stringify(x));

const D = (y, m, d, h = 12, mi = 0) => new Date(y, m - 1, d, h, mi).getTime();
const K = (y, m, d) => A.localDayKey(D(y, m, d));
const cases = [
  // first event after the window start: the fill starts at the first event day, not `from`
  { name: 'startsAtFirstEvent_springDst', from: D(2026, 3, 1, 0), to: D(2026, 4, 5, 18),
    series: [{ d: K(2026, 3, 20), v: 5 }, { d: K(2026, 3, 29), v: 7 }, { d: K(2026, 4, 2), v: 3 }] },
  // first event on the window-start day, mid-day `from`: the fill starts at that local midnight
  { name: 'firstEventOnFromDay', from: D(2026, 9, 1, 15), to: D(2026, 9, 20, 23),
    series: [{ d: K(2026, 9, 1), v: 2 }, { d: K(2026, 9, 10), v: 4 }] },
  // autumn DST change (2026-10-25 is a 25-hour day)
  { name: 'autumnDst', from: D(2026, 10, 1, 0), to: D(2026, 11, 3, 9),
    series: [{ d: K(2026, 10, 24), v: 1 }, { d: K(2026, 10, 26), v: 2 }, { d: K(2026, 11, 2), v: 6 }] },
  // all-time window (from = 0) spanning > 3700 days: older days are cut off (PWA quirk)
  { name: 'capAt3700Days', from: 0, to: D(2026, 9, 20, 12),
    series: [{ d: K(2010, 1, 5), v: 100 }, { d: K(2015, 6, 1), v: 4 }, { d: K(2016, 7, 4), v: 9 }, { d: K(2016, 7, 6), v: 8 }, { d: K(2026, 9, 19), v: 2 }] },
  { name: 'allTimeShort', from: 0, to: D(2026, 9, 20, 12),
    series: [{ d: K(2026, 8, 30), v: 3 }, { d: K(2026, 9, 2), v: 1 }] },
  { name: 'empty', from: D(2026, 9, 1, 0), to: D(2026, 9, 20, 23), series: [] },
];
const out = { tz: process.env.TZ, maxDays: A.AN_FILL_MAX_DAYS, cases: [], fixture: {} };
for (const c of cases) {
  out.cases.push({ ...c,
    fill: clean(A.anFillDays(c.series, c.from, c.to)),
    week: clean(A.anBreakdown(c.series, c.from, c.to, 'week')),
    month: clean(A.anBreakdown(c.series, c.from, c.to, 'month')) });
}
const g = JSON.parse(fs.readFileSync(path.join(__dirname, 'goldens.json'), 'utf8'));
for (const [name, c] of Object.entries(g.cases)) {
  out.fixture[name] = {
    fill: c.series.map(s => clean(A.anFillDays(s, c.from, c.to))),
    breakdownWeek: c.series.map(s => clean(A.anBreakdown(s, c.from, c.to, 'week'))),
    breakdownMonth: c.series.map(s => clean(A.anBreakdown(s, c.from, c.to, 'month'))),
  };
}
fs.writeFileSync(path.join(__dirname, 'fill_goldens.json'), JSON.stringify(out, null, 1));
console.log('cases', out.cases.map(c => c.name + ':' + c.fill.length + '/' + c.week.length + '/' + c.month.length).join(' '));
