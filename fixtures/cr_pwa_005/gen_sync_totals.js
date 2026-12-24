// node gen_sync_totals.js SYNC.js > sync_totals.json   (see README.md)
// Runs the real merge() and _maxOrderingTs() of the web app. RANDOM=n sets the number of random cases.
const fs = require('fs'), path = require('path'), vm = require('vm'), cp = require('child_process');
const ZONES = ['UTC', 'America/Los_Angeles', 'Europe/Bratislava', 'Pacific/Auckland'];
if(!process.env.GEN_ZONE){
  const out = { changed: {}, cases: [], ordering: [] };
  for(const z of ZONES){
    const part = JSON.parse(cp.execFileSync(process.execPath, [__filename, process.argv[2]], { env: Object.assign({}, process.env, { TZ: z, GEN_ZONE: z }), maxBuffer: 1 << 29 }));
    Object.assign(out.changed, part.changed); out.cases.push(...part.cases); out.ordering.push(...part.ordering);
  }
  const list = a => '[\n' + a.map(x => JSON.stringify(x)).join(',\n') + '\n]';
  process.stdout.write('{\n"changed": {\n' + Object.keys(out.changed).sort().map(k => JSON.stringify(k) + ': ' + JSON.stringify(out.changed[k])).join(',\n') +
    '\n},\n"cases": ' + list(out.cases) + ',\n"ordering": ' + list(out.ordering) + '\n}\n');
  return;
}
const Z = process.env.GEN_ZONE, noop = () => {}, copy = x => JSON.parse(JSON.stringify(x));
const src = new vm.Script(fs.readFileSync(process.argv[2], 'utf8').replace(/\/\* BEGIN_BOOT_GATE \*\/[\s\S]*?\/\* END_BOOT_GATE \*\//, '').replace(/\r?\nsyncInit\(\);\s*$/, '\n'));
const stable = x => Array.isArray(x) ? '[' + x.map(stable) + ']' : x && typeof x === 'object' ? '{' + Object.keys(x).sort().map(k => JSON.stringify(k) + ':' + stable(x[k])) + '}' : JSON.stringify(x);
function load(now, events, dev){
  class FrozenDate extends Date { constructor(...a){ if(a.length) super(...a); else super(now); } static now(){ return now; } }
  const s = { window: {}, navigator: { onLine: true }, document: { addEventListener: noop, getElementById: () => null },
    localStorage: { getItem: () => null, setItem: noop, removeItem: noop }, setTimeout: () => 0, clearTimeout: noop, setInterval: () => 0,
    console, toast: noop, render: noop, save: noop, uid: () => 'x', Date: FrozenDate, logEvent: e => events.push(copy(e)) };
  s.globalThis = s; s.self = s; vm.createContext(s); src.runInContext(s); s.syncDeviceId = () => dev;
  return s;
}
function run(now, i){
  const events = [], s = load(now, events, i.localDeviceId);
  const result = copy(s.merge(copy(i.base), copy(i.local), copy(i.remote), i.remoteSavedAt, i.localSavedAt, i.localDeviceId, i.remoteDeviceId));
  return { result, events: copy(events) };
}
const changed = {}, cases = [], ordering = [];

// 1. The cases of fixtures/opti/G2_G3_core whose result is different now.
const core = path.join(__dirname, '../opti/G2_G3_core');
for(const f of fs.readdirSync(core).filter(f => f.endsWith('.json')).sort()){
  const v = JSON.parse(fs.readFileSync(path.join(core, f)));
  if(v.tz !== Z) continue;
  const r = run(v.now, v.input);
  if(stable(r.result) !== stable(v.result) || stable(r.events) !== stable(v.events)) changed[f] = r;
}

if(Z === 'UTC'){
  const now = Date.parse('2026-12-01T12:00:00Z'), old = now - 36e5, day = 20261201, ahead = now + 864e5;
  const state = (ch, h) => ({
    tasks: [Object.assign({ id: 'h1', type: 'habit', title: 'Walk', value: 1, cUp: 5, cDown: 1, cResetOn: day, updatedAt: old, createdAt: old }, h)],
    rewards: [], tags: [], devices: [], an: { views: [], metrics: [] }, pause: { paused: false, pausedDays: [], at: 0 },
    history: [], charHistory: [], monthlyBackups: [], lastCron: day, deletions: [],
    char: Object.assign({ name: 'h', lvl: 3, xp: 20, hp: 40, maxHp: 50, mp: 5, gold: 100, updatedAt: old }, ch) });
  const add = (name, base, local, remote, localSavedAt) => {
    const input = { base, local, remote, remoteSavedAt: now - 1000, localSavedAt: localSavedAt || null, localDeviceId: 'devA', remoteDeviceId: 'devB' };
    cases.push(Object.assign({ name, tz: Z, now, input }, run(now, input)));
  };
  const abs = { devA: { ua: old, xp: 900, gold: 900, mp: 50 }, devB: { ua: old, xp: 900, gold: 900, mp: 50 } };

  // 2. One case for each corrected rule.
  add('F1 old high abs values are not subtracted', state({ abs }), state({ abs, gold: 105, updatedAt: old + 10 }), state({ abs, gold: 107, updatedAt: old + 20 }));
  const cAbs = { devA: { ua: old, cUp: 90, cDown: 9 }, devB: { ua: old, cUp: 90, cDown: 9 } };
  add('F1 old high cAbs values are not subtracted', state({}, { cAbs }), state({}, { cAbs, cUp: 6, updatedAt: old + 10 }), state({}, { cAbs, cUp: 7, updatedAt: old + 20 }));
  add('F22 +30 here and -30 there are both counted', state(), state({ gold: 130, updatedAt: old + 10 }), state({ gold: 70, updatedAt: old + 20 }));
  add('F22 the same with xp', state(), state({ xp: 30, updatedAt: old + 10 }), state({ xp: 10, updatedAt: old + 20 }));
  add('F21 unchanged character from the future takes the gain', state({ updatedAt: ahead }), state({ updatedAt: ahead }), state({ gold: 110, updatedAt: old + 20 }));
  add('F21 unchanged character that is newer stays', state({ updatedAt: old + 50 }), state({ updatedAt: old + 50 }), state({ gold: 110, updatedAt: old + 20 }));
  add('F63 unchanged task from the future takes the edit', state({}, { updatedAt: ahead }), state({}, { updatedAt: ahead }), state({}, { title: 'Run', updatedAt: old + 20 }));
  add('F63 unchanged task that is newer stays', state({}, { updatedAt: old + 50 }), state({}, { updatedAt: old + 50 }), state({}, { title: 'Run', updatedAt: old + 20 }));
  add('F35 no base: the higher counter, not the sum', null, state({}, { cUp: 50, updatedAt: old + 10 }), state({}, { cUp: 52, updatedAt: old + 20 }));

  // 2b. F86, F90: a damaged row or list in one of the three copies is skipped and stops nothing.
  const sub = [{ id: 'c1', text: 'step', done: false }], plan = o => Object.assign({ id: 't1', type: 'todo', title: 'Plan', value: 0, updatedAt: old, createdAt: old, checklist: sub }, o);
  const full = () => { const s = state(); s.tasks.push(plan()); s.rewards.push({ id: 'r', title: 'tea', cost: 1, updatedAt: old }); s.tags.push({ id: 'g', name: 'home', updatedAt: old });
    s.devices.push({ id: 'devA', name: 'A', updatedAt: old }); s.an.views.push({ id: 'v', name: 'V', updatedAt: old }); s.deletions.push({ id: 'gone', at: old }); s.monthlyBackups.push('2026-11'); return s; };
  const damage = { 'an null': { an: null }, 'views [null]': { an: { views: [null], metrics: {} } }, 'monthlyBackups {}': { monthlyBackups: {} } };
  for(const k of ['tasks', 'rewards', 'tags', 'devices', 'deletions'])
    for(const v of [[null], {}, [{ title: 'no id' }]]) damage[k + ' ' + JSON.stringify(v)] = { [k]: v };
  for(const v of [{}, [null], [{ text: 'no id' }]]) damage['checklist ' + JSON.stringify(v)] = { tasks: [plan({ checklist: v, updatedAt: old + 30 }), plan({ id: 't2', checklist: v })] };
  for(const k in damage) for(const side of ['base', 'local', 'remote']){
    const i = { base: full(), local: full(), remote: full() };
    i.local.char.gold = 105; i.local.char.updatedAt = old + 10;
    Object.assign(i[side], copy(damage[k]));
    add('damaged ' + side + ': ' + k, i.base, i.local, i.remote);
  }
  { const mine = full(), theirs = full(); mine.tasks[1].title = 'edited'; mine.tasks[1].updatedAt = old + 40; theirs.tasks[1].checklist = {}; theirs.tasks[1].updatedAt = old + 50;
    add('damaged checklist, both sides changed the task', full(), mine, theirs); }

  // 3. Random pairs of edits.
  let r = 20261223; const rnd = () => { r = (r * 1664525 + 1013904223) >>> 0; return r / 4294967296; }, pick = n => Math.floor(rnd() * n);
  const stamp = () => rnd() < .1 ? ahead + pick(1000) : old + pick(36e5);
  const edit = (s, dev) => {
    s = copy(s);
    if(rnd() < .75){ const c = s.char, ua = stamp(), g = pick(60) - 25;
      c.gold = Math.max(0, c.gold + g); c.xp = Math.max(0, c.xp + pick(40) - 10); if(rnd() < .3) c.lvl += pick(3) - 1; if(rnd() < .3) c.mp = pick(9); if(rnd() < .3) c.hp = pick(50);
      if(rnd() < .4) c.abs = { devA: { ua, xp: pick(900), gold: pick(300), mp: pick(9) }, devB: { ua, xp: pick(900), gold: pick(300), mp: pick(9) } };
      c.updatedAt = ua; }
    for(const t of s.tasks) if(rnd() < .75){
      if('cUp' in t){ t.cUp = Math.max(0, t.cUp + pick(7) - 2); if(rnd() < .3) t.cDown += pick(3); if(rnd() < .2){ t.cUp = pick(3); t.cDown = 0; t.cResetOn = day + pick(2); }
        if(rnd() < .4) t.cAbs = { [dev]: { ua: t.updatedAt, cUp: pick(20), cDown: pick(5) }, devC: { ua: 5, cUp: pick(20), cDown: 0 } }; }
      if(rnd() < .4) t.title = 'T' + pick(9);
      if(t.checklist && rnd() < .5){ const c = t.checklist[pick(2)]; c.done = !c.done; c.touchedAt = stamp(); }
      t.updatedAt = stamp();
    }
    if(rnd() < .15) s.deletions.push({ id: s.tasks.splice(pick(s.tasks.length), 1)[0].id, at: stamp() });
    return s;
  };
  for(let k = 0, n = Number(process.env.RANDOM || 40); k < n; k++){
    const start = state({ updatedAt: stamp() });
    if(rnd() < .3) delete start.tasks[0].cResetOn;
    start.tasks[0].updatedAt = stamp();
    start.tasks.push({ id: 't1', type: 'todo', title: 'Plan', value: 0, updatedAt: stamp(), createdAt: old, checklist: [{ id: 'c1', text: 'a', done: false }, { id: 'c2', text: 'b', done: false }] });
    add('random ' + k, rnd() < .1 ? null : start, edit(start, 'devA'), edit(start, 'devB'), rnd() < .2 ? old + pick(36e5) : null);
  }

  // 4. The newest stamp the clock follows: a row from the future is skipped, not the whole call (F9).
  const order = (name, st) => {
    const log = [], v = load(now, log, 'devA')._maxOrderingTs(copy(st));
    ordering.push({ name, now, state: st, opti: String(v), clockSkew: log.map(e => e.remoteTs) });
  };
  order('nothing from the future', state());
  order('a character from the future', state({ updatedAt: ahead }));
  order('a task and a tag from the future', Object.assign(state({}, { updatedAt: ahead }), { tags: [{ id: 'g', updatedAt: ahead + 5 }, { id: 'k', updatedAt: old + 7 }] }));
  order('exactly at the limit, and one above', state({ updatedAt: now + 120000 }, { updatedAt: now + 120001 }));
  order('pause and views count', Object.assign(state(), { pause: { paused: true, pausedDays: [], at: old + 9 }, an: { views: [{ id: 'v', updatedAt: old + 8 }], metrics: [] } }));
}

{ // 5. Review group 3 (F4, F36, F41, F48, F49, F52, F53, F64): random days with dailies, new days, order, pause and chart, near midnight in each zone.
  let r = 20261224 + Z.length; const rnd = () => { r = (r * 1664525 + 1013904223) >>> 0; return r / 4294967296; }, pick = n => Math.floor(rnd() * n);
  const H = 36e5, stampOf = ms => { const d = new Date(ms); return d.getFullYear() * 10000 + (d.getMonth() + 1) * 100 + d.getDate(); };
  for(let k = 0, n = Number(process.env.RANDOM || 20); k < n; k++){
    const now = new Date(2026, 11, 1 + pick(3), pick(2) ? 23 : 0, pick(60)).getTime(), old = now - 50 * H, today = stampOf(now), before = stampOf(now - 24 * H);
    const at = () => rnd() < .08 ? now + 24 * H * (1 + pick(5)) : old + pick(50 * H);
    const list = () => ['a', 'b', 'c'].slice(0, pick(4)).map(id => { const c = { id, text: id, done: rnd() < .4 }; if(rnd() < .7) c.touchedAt = at(); return c; });
    const tick = t => { t.done = true; t.doneAt = at(); t.doneDay = rnd() < .85 ? stampOf(t.doneAt) : today; delete t.missedOn; };
    const daily = id => { const t = { id, type: 'daily', title: id, value: 0, done: false, streak: 0, updatedAt: old, createdAt: old, checklist: list() }; if(rnd() < .5) tick(t); else if(rnd() < .4) t.missedOn = before; return t; };
    const base = { tasks: ['d1', 'd2', 'd3', 'd4'].map(daily), rewards: ['r1', 'r2', 'r3'].map(id => ({ id, title: id, cost: 1, updatedAt: old })), tags: [],
      devices: [{ id: 'devA', name: 'A', updatedAt: old }, { id: 'devB', name: 'B', updatedAt: old }], an: { views: [], metrics: [] }, pause: { paused: rnd() < .5, pausedDays: [], at: old },
      history: [], charHistory: [{ date: now - 48 * H, lvl: 2, xp: 5, hp: 50 }, { date: now - 24 * H, lvl: 3, xp: 5, hp: 40 }], monthlyBackups: [], lastCron: before, deletions: [], char: { name: 'h', lvl: 3, xp: 20, hp: 40, mp: 5, gold: 100, updatedAt: old } };
    const day = s => { s.lastCron = today; for(const t of s.tasks) if(t.type === 'daily'){ if(!t.done && rnd() < .7) t.missedOn = before; t.done = false; t.checklist.forEach(c => { c.done = false; }); } };
    const edit = dev => {
      const s = copy(base);
      if(rnd() < .4) day(s);
      for(const t of s.tasks) if(rnd() < .5){
        const w = pick(5);
        if(w === 0) tick(t); else if(w === 1){ t.done = false; delete t.doneAt; delete t.doneDay; } else if(w === 2) t.title += dev; else if(w === 3) t.checklist.forEach(c => { if(rnd() < .5){ c.done = !c.done; c.touchedAt = at(); } }); else t.missedOn = before;
        if(rnd() < .9) t.updatedAt = at();
      }
      if(rnd() < .4) day(s);
      if(rnd() < .4) s.tasks.splice(pick(4), 0, s.tasks.splice(pick(4), 1)[0]);
      if(rnd() < .4) s.rewards.splice(pick(3), 0, s.rewards.splice(pick(3), 1)[0]);
      if(rnd() < .4) s.tasks.splice(rnd() < .7 ? 0 : pick(4), 0, { id: 'n' + dev, type: 'todo', title: 'new', value: 0, updatedAt: now - 5, createdAt: now - 5 });
      if(rnd() < .15) s.deletions.push({ id: s.tasks.splice(pick(4), 1)[0].id, at: at() });
      if(rnd() < .3) s.devices.reverse();
      if(rnd() < .5){ s.pause.paused = rnd() < .5; s.pause.at = at(); if(rnd() < .5) s.pause.pausedDays.push(before); }
      if(rnd() < .2) delete s.pause.paused;
      if(rnd() < .6) s.charHistory.push({ date: now - pick(3) * H, lvl: 2 + pick(3), xp: pick(3), hp: pick(50) });
      if(rnd() < .2) s.charHistory[1] = { date: s.charHistory[1].date + pick(2) * 1000, lvl: 2 + pick(2), xp: 1, hp: pick(3) };
      return s;
    };
    const input = { base: rnd() < .1 ? null : base, local: edit('A'), remote: edit('B'), remoteSavedAt: now - 1000, localSavedAt: null, localDeviceId: 'devA', remoteDeviceId: 'devB' };
    cases.push(Object.assign({ name: 'days ' + Z + ' ' + k, tz: Z, now, input }, run(now, input)));
  }
}
process.stdout.write(JSON.stringify({ changed, cases, ordering }));
