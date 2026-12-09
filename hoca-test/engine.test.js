// node --test hoca-test/*.test.js
const test = require('node:test');
const assert = require('node:assert');
const E = require('../docs/engine.js');
const S = require('../docs/synth.js');

const S0 = { margin: 50, lev: 10, target: 4 };

test('az veriyle hazır değil', () => {
  const A = E.analyze({ k1: S.klines(30), s: S0 });
  assert.equal(A.ready, false);
});

test('her rejimde tutarlı plan üretir', () => {
  const seen = new Set();
  for (let seed = 1; seed <= 40; seed++) {
    const k1 = S.klines(400, { seed });
    const price = k1[k1.length - 1].c;
    const A = E.analyze({ k1, s: S0, tick: 0.01, book: S.book(price, seed), now: k1[k1.length - 1].t + 30000 });
    assert.ok(A.ready);
    seen.add(A.decision.action);
    for (const P of [A.plans.long, A.plans.short]) {
      const d = P.side === 'long' ? 1 : -1;
      assert.ok((P.tp - P.entry) * d > 0, 'TP doğru tarafta ' + JSON.stringify(P));
      assert.ok((P.entry - P.sl) * d > 0, 'stop doğru tarafta');
      assert.ok(P.rr > 0 && Number.isFinite(P.money.win) && P.money.loss < 0);
    }
    const D = A.decision;
    assert.ok(D.headline && D.sub, 'metin var');
    if (D.plan) assert.ok(D.why.length >= 1);
    assert.ok(A.scores.long >= 0 && A.scores.long <= 100);
  }
  assert.ok(seen.size >= 2, 'farklı kararlar: ' + [...seen]);
});

test('range tespiti', () => {
  // düzgün yatay bant: 30.60-30.90
  const k1 = []; let t = 0;
  for (let i = 0; i < 300; i++) {
    const c = 30.75 + 0.13 * Math.sin(i / 6) + (i % 3 - 1) * 0.01;
    k1.push({ t: (t += 60000), o: c, h: c + 0.03, l: c - 0.03, c, v: 1000, tb: 500 });
  }
  const A = E.analyze({ k1, s: S0, tick: 0.01, closedOnly: true, now: t + 60000 });
  assert.ok(A.range, 'range bulunmalı');
  assert.ok(A.range.lo < 30.66 && A.range.hi > 30.84, JSON.stringify(A.range));
  assert.equal(A.regime, 'range');
});

test('sert hareket sonrası bekle', () => {
  const k1 = S.klines(300, { seed: 5 });
  const last = k1[k1.length - 1];
  for (let j = 0; j < 3; j++) {
    const b = k1[k1.length - 3 + j], p0 = last.c + j * 0.25;
    Object.assign(b, { o: p0, h: p0 + 0.27, l: p0, c: p0 + 0.25 });
  }
  const A = E.analyze({ k1, s: S0, tick: 0.01, closedOnly: true, now: last.t + 60000 });
  assert.ok(A.shock);
  assert.equal(A.decision.action, 'wait');
});

test('pozisyon danışmanı', () => {
  const k1 = S.klines(300, { seed: 9 });
  const A = E.analyze({ k1, s: S0, tick: 0.01, closedOnly: true, now: k1[k1.length - 1].t + 60000 });
  const r = E.advise(A, { side: 'long', entry: A.price - 0.05, lev: 10, margin: 50 });
  assert.ok(r.head && r.lines.length >= 2 && r.pnl > 0);
  const r2 = E.advise(A, { side: 'long', entry: A.price + 2, lev: 10, margin: 50 });
  assert.match(r2.head, /KAPAT|ZARAR|TUT/);
});

test('simülasyon', () => {
  const o = { side: 'long', how: 'level', entry: 30.0, tp: 30.2, sl: 29.9 };
  const bars = [{ h: 30.05, l: 29.98, c: 30.01 }, { h: 30.21, l: 30.0, c: 30.2 }];
  assert.equal(E.simulate(o, bars, { fillBars: 4, maxBars: 15, tick: 0.01 }).res, 'tp');
  const bars2 = [{ h: 30.05, l: 29.98, c: 30.01 }, { h: 30.21, l: 29.85, c: 30.2 }];
  assert.equal(E.simulate(o, bars2, { fillBars: 4, maxBars: 15, tick: 0.01 }).res, 'sl', 'aynı mumda ikisi de: kötümser');
  assert.equal(E.simulate(o, [{ h: 30.3, l: 30.05, c: 30.1 }], { fillBars: 1, maxBars: 15, tick: 0.01 }).res, 'nofill');
});

test('geçmiş test hızlı ve sonuç üretir', () => {
  const k1 = S.klines(1500, { seed: 11 });
  const t0 = Date.now();
  const bt = E.backtest(k1, S0, 0.01);
  const ms = Date.now() - t0;
  console.log(`backtest: ${bt.n} işlem, %${(bt.winRate * 100).toFixed(0)} kazanç, net ${bt.net.toFixed(2)}$, tp/sl/süre ${bt.tp}/${bt.sl}/${bt.time}, ${ms} ms`);
  assert.ok(bt.n > 5);
  assert.ok(ms < 8000);
});
