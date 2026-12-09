/* SOXL Akıl Hocası — analiz motoru.
 * Saf fonksiyonlar: tarayıcıda (window.Engine) ve node'da (require) çalışır.
 * Girdi: 1 dk mumlar (+ varsa emir defteri, canlı işlemler, türev verileri).
 * Çıktı: rejim, seviyeler, long/short/range planları, puanlar ve Türkçe karar metni.
 */
(function (root, factory) {
  const M = factory();
  if (typeof module === 'object' && module.exports) module.exports = M;
  else root.Engine = M;
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  const DEFAULTS = {
    margin: 50, lev: 10, target: 4, mmr: 0.015,
    makerFee: 0.0002, takerFee: 0.0005, horizon: 5,
    fillBars: 4, maxBars: 15,
  };

  // ---------- yardımcılar
  const sum = a => { let s = 0; for (const x of a) s += x; return s; };
  const mean = a => (a.length ? sum(a) / a.length : 0);
  const median = a => {
    if (!a.length) return 0;
    const b = [...a].sort((x, y) => x - y), m = b.length >> 1;
    return b.length % 2 ? b[m] : (b[m - 1] + b[m]) / 2;
  };
  const clamp = (x, a, b) => Math.max(a, Math.min(b, x));
  const decimals = t => {
    const s = String(t);
    if (s.includes('e-')) return +s.split('e-')[1];
    const i = s.indexOf('.');
    return i < 0 ? 0 : s.length - i - 1;
  };
  function roundTick(p, tick, mode) {
    const n = p / tick;
    const r = mode === 'down' ? Math.floor(n + 1e-9) : mode === 'up' ? Math.ceil(n - 1e-9) : Math.round(n);
    return +(r * tick).toFixed(decimals(tick));
  }
  function fmtP(p, tick) { return Number.isFinite(p) ? p.toFixed(Math.max(2, decimals(tick))) : '—'; }
  function fmtUsd(x) {
    if (!Number.isFinite(x)) return '—';
    const a = Math.abs(x);
    const s = a >= 1e6 ? (a / 1e6).toFixed(1) + 'M' : a >= 1e3 ? (a / 1e3).toFixed(a >= 1e4 ? 0 : 1) + 'k' : a.toFixed(2);
    return (x < 0 ? '−' : '') + '$' + s;
  }
  const signUsd = x => (x >= 0 ? '+' : '') + fmtUsd(x);

  // ---------- göstergeler
  function ema(v, n) {
    const k = 2 / (n + 1), out = new Array(v.length);
    let e = v[0];
    for (let i = 0; i < v.length; i++) { e = i ? v[i] * k + e * (1 - k) : v[0]; out[i] = e; }
    return out;
  }
  function atr(k, n) {
    const out = new Array(k.length);
    let a = null;
    for (let i = 0; i < k.length; i++) {
      const tr = i ? Math.max(k[i].h - k[i].l, Math.abs(k[i].h - k[i - 1].c), Math.abs(k[i].l - k[i - 1].c)) : k[i].h - k[i].l;
      a = a === null ? tr : (a * (n - 1) + tr) / n;
      out[i] = a;
    }
    return out;
  }
  function rsi(c, n) {
    const out = new Array(c.length).fill(50);
    let g = 0, l = 0;
    for (let i = 1; i < c.length; i++) {
      const d = c[i] - c[i - 1], up = Math.max(d, 0), dn = Math.max(-d, 0);
      if (i <= n) { g += up / n; l += dn / n; } else { g = (g * (n - 1) + up) / n; l = (l * (n - 1) + dn) / n; }
      out[i] = l === 0 ? (g === 0 ? 50 : 100) : 100 - 100 / (1 + g / l);
    }
    return out;
  }
  function vwap(k) {
    let pv = 0, v = 0;
    for (const b of k) { const tp = (b.h + b.l + b.c) / 3; pv += tp * b.v; v += b.v; }
    if (!v) return { p: k[k.length - 1].c, sd: 0 };
    const p = pv / v;
    let q = 0;
    for (const b of k) { const tp = (b.h + b.l + b.c) / 3; q += b.v * (tp - p) ** 2; }
    return { p, sd: Math.sqrt(q / v) };
  }
  function efficiency(c, n) {
    n = Math.min(n, c.length - 1);
    if (n < 2) return 0;
    let path = 0;
    for (let i = c.length - n; i < c.length; i++) path += Math.abs(c[i] - c[i - 1]);
    return path ? Math.abs(c[c.length - 1] - c[c.length - 1 - n]) / path : 0;
  }
  function aggregate(k, m) {
    const ms = m * 60000, out = [];
    for (const b of k) {
      const t = Math.floor(b.t / ms) * ms, o = out[out.length - 1];
      if (o && o.t === t) { o.h = Math.max(o.h, b.h); o.l = Math.min(o.l, b.l); o.c = b.c; o.v += b.v; o.tb += b.tb; }
      else out.push({ t, o: b.o, h: b.h, l: b.l, c: b.c, v: b.v, tb: b.tb });
    }
    return out;
  }
  function pivots(k, w, from) {
    const out = [];
    for (let i = Math.max(w, from || 0); i < k.length - w; i++) {
      let hi = true, lo = true;
      for (let j = i - w; j <= i + w; j++) {
        if (j === i) continue;
        if (k[j].h > k[i].h) hi = false;
        if (k[j].l < k[i].l) lo = false;
      }
      if (hi) out.push({ p: k[i].h, type: 'H', i });
      if (lo) out.push({ p: k[i].l, type: 'L', i });
    }
    return out;
  }
  // taker alış - satış, hacme oranla (-1..1)
  function klineFlow(k, n) {
    const seg = k.slice(-n);
    const v = sum(seg.map(b => b.v));
    return v ? sum(seg.map(b => 2 * b.tb - b.v)) / v : 0;
  }
  function tradeFlow(trades, now) {
    let b60 = 0, s60 = 0, n60 = 0, b180 = 0, s180 = 0, big = [];
    const qs = trades.filter(t => now - t.t <= 180000).map(t => t.q);
    const bigQ = Math.max(median(qs) * 8, 1e-9);
    for (const t of trades) {
      const age = now - t.t;
      if (age > 180000) continue;
      const buy = !t.m;
      if (buy) b180 += t.q; else s180 += t.q;
      if (age <= 60000) { n60++; if (buy) b60 += t.q; else s60 += t.q; }
      if (t.q >= bigQ && age <= 120000) big.push(t);
    }
    return {
      n60, b60, s60, b180, s180,
      f60: b60 + s60 ? (b60 - s60) / (b60 + s60) : 0,
      f180: b180 + s180 ? (b180 - s180) / (b180 + s180) : 0,
      bigBuy: big.filter(t => !t.m).length, bigSell: big.filter(t => t.m).length,
    };
  }

  // ---------- emir defteri
  function bookStats(book, price, tick) {
    if (!book || !book.bids || !book.bids.length || !book.asks || !book.asks.length) return null;
    const bid = book.bids[0][0], ask = book.asks[0][0];
    const within = (lv, pct) => { let s = 0; for (const [p, q] of lv) if (Math.abs(p - price) / price <= pct) s += q; return s; };
    const b03 = within(book.bids, 0.003), a03 = within(book.asks, 0.003);
    const b1 = within(book.bids, 0.01), a1 = within(book.asks, 0.01);
    const bin = Math.max(tick, roundTick(price * 0.0007, tick));
    const bins = (lv, side) => {
      const m = new Map();
      for (const [p, q] of lv) {
        if (Math.abs(p - price) / price > 0.02) continue;
        const key = Math.round(p / bin);
        const o = m.get(key) || { usd: 0, p, top: 0, side };
        o.usd += p * q;
        if (q > o.top) { o.top = q; o.p = p; }
        m.set(key, o);
      }
      return [...m.values()];
    };
    const bb = bins(book.bids, 'bid'), ab = bins(book.asks, 'ask');
    const med = median([...bb, ...ab].map(x => x.usd)) || 1;
    const isWall = x => x.usd >= Math.max(3.5 * med, 3000);
    const near = (a, b) => Math.abs(a.p - price) - Math.abs(b.p - price);
    return {
      bid, ask, spread: ask - bid,
      imb03: b03 + a03 ? (b03 - a03) / (b03 + a03) : 0,
      imb1: b1 + a1 ? (b1 - a1) / (b1 + a1) : 0,
      bidUsd1: b1 * price, askUsd1: a1 * price, binMed: med,
      bidWalls: bb.filter(isWall).sort(near).slice(0, 4),
      askWalls: ab.filter(isWall).sort(near).slice(0, 4),
    };
  }

  // ---------- range (yatay bant) tespiti
  function findRange(k, A) {
    for (const W of [180, 120, 90, 60, 40]) {
      if (k.length < W + 1) continue;
      const seg = k.slice(-W);
      const hs = seg.map(b => b.h).sort((a, b) => a - b), ls = seg.map(b => b.l).sort((a, b) => a - b);
      const hi = hs[Math.floor(0.95 * (hs.length - 1))], lo = ls[Math.ceil(0.05 * (ls.length - 1))];
      const w = hi - lo;
      if (w <= 0) continue;
      const wA = w / A;
      if (wA < 4 || wA > 30) continue;
      const er = efficiency(seg.map(b => b.c), W - 1);
      let top = 0, bot = 0, state = 0;
      for (const b of seg) {
        if (b.h >= hi - 0.18 * w) { if (state !== 1) { top++; state = 1; } }
        else if (b.l <= lo + 0.18 * w) { if (state !== -1) { bot++; state = -1; } }
      }
      const outside = seg.filter(b => b.c > hi + 0.1 * w || b.c < lo - 0.1 * w).length / W;
      const cur = seg[seg.length - 1].c;
      const inside = cur >= lo - 0.1 * w && cur <= hi + 0.1 * w;
      if (top >= 2 && bot >= 2 && er < 0.35 && outside < 0.08 && inside) return { W, hi, lo, w, top, bot, er };
    }
    return null;
  }

  // ---------- seviyeler
  function buildLevels(o) {
    const { k1, k5, A1, tick, price, vw, range, bk, t24 } = o;
    const raw = [];
    const add = (p, kind, str, extra) => { if (Number.isFinite(p) && Math.abs(p - price) / price < 0.04) raw.push(Object.assign({ p, kind, str }, extra || {})); };
    const n = k1.length;
    for (const v of pivots(k1, 3, Math.max(0, n - 240))) add(v.p, v.type === 'H' ? 'tepe1' : 'dip1', 1 + 0.5 * (v.i > n - 60));
    for (const v of pivots(k5, 2, 0)) add(v.p, v.type === 'H' ? 'tepe5' : 'dip5', 2);
    if (range) { add(range.hi, 'rangeT', 2.5); add(range.lo, 'rangeD', 2.5); }
    add(vw.p, 'vwap', 1.5);
    const step = price >= 20 ? 0.5 : price >= 5 ? 0.1 : 0.05;
    for (let r = Math.floor(price / step) - 1; r <= Math.ceil(price / step) + 1; r++) add(+(r * step).toFixed(4), 'yuvarlak', 0.5);
    if (t24) { add(t24.high, 'h24', 2); add(t24.low, 'l24', 2); }
    if (bk) {
      for (const w of [...bk.bidWalls, ...bk.askWalls]) add(w.p, w.side === 'bid' ? 'alisDuvari' : 'satisDuvari', 1 + Math.min(3, Math.log2(w.usd / bk.binMed)), { usd: w.usd });
    }
    raw.sort((a, b) => a.p - b.p);
    const tol = Math.max(0.35 * A1, 2 * tick, price * 0.0005);
    const out = [];
    for (const r of raw) {
      const L = out[out.length - 1];
      if (L && r.p - L.loP <= tol) {
        L.ps.push(r.p); L.ws.push(r.str); L.hiP = r.p;
        L.kinds[r.kind] = (L.kinds[r.kind] || 0) + 1;
        L.strength += r.str;
        if (r.usd) L.usd = (L.usd || 0) + r.usd;
      } else {
        out.push({ ps: [r.p], ws: [r.str], hiP: r.p, loP: r.p, kinds: { [r.kind]: 1 }, strength: r.str, usd: r.usd || 0 });
      }
    }
    for (const L of out) {
      // duvar varsa seviyeyi duvarın fiyatına, yoksa ağırlıklı ortalamaya oturt
      const wall = Object.keys(L.kinds).some(k => k.endsWith('Duvari'));
      L.p = wall ? L.ps[L.ws.indexOf(Math.max(...L.ws))] : sum(L.ps.map((p, i) => p * L.ws[i])) / sum(L.ws);
      L.p = roundTick(L.p, tick);
      L.strength = Math.min(L.strength, 10);
      delete L.ps; delete L.ws; delete L.hiP; delete L.loP;
    }
    return out;
  }
  function levelDesc(L) {
    const k = L.kinds, parts = [];
    const piv = (k.tepe1 || 0) + (k.dip1 || 0) + (k.tepe5 || 0) + (k.dip5 || 0);
    if (k.rangeT) parts.push('range tepesi');
    if (k.rangeD) parts.push('range dibi');
    if (piv) parts.push(piv + ' dokunuş');
    if (k.vwap) parts.push('VWAP');
    if (k.h24) parts.push('24s zirve');
    if (k.l24) parts.push('24s dip');
    if (k.alisDuvari) parts.push(fmtUsd(L.usd) + ' alış duvarı');
    if (k.satisDuvari) parts.push(fmtUsd(L.usd) + ' satış duvarı');
    if (k.yuvarlak && parts.length < 2) parts.push('yuvarlak sayı');
    return parts.join(', ') || 'seviye';
  }

  // ---------- para hesapları
  function liqPrice(side, entry, lev, mmr) {
    return side === 'long' ? entry * (1 - 1 / lev + mmr) : entry * (1 + 1 / lev - mmr);
  }
  function money(side, entry, tp, sl, s, entryTaker) {
    const d = side === 'long' ? 1 : -1, notional = s.margin * s.lev, qty = notional / entry;
    const feeIn = notional * (entryTaker ? s.takerFee : s.makerFee);
    return {
      qty, notional,
      win: qty * (tp - entry) * d - feeIn - qty * tp * s.makerFee,
      loss: qty * (sl - entry) * d - feeIn - qty * sl * s.takerFee,
      liq: liqPrice(side, entry, s.lev, s.mmr),
    };
  }
  function finalize(P, x) {
    const { s, A1 } = x, d = P.side === 'long' ? 1 : -1;
    P.slD = Math.abs(P.entry - P.sl);
    P.tpD = (P.tp - P.entry) * d;
    P.rr = P.slD ? P.tpD / P.slD : 0;
    P.eta = Math.max(1, Math.round((P.tpD / (0.8 * A1)) ** 2));
    P.money = money(P.side, P.entry, P.tp, P.sl, s, P.how === 'now');
    P.rrNet = P.money.loss < 0 ? P.money.win / -P.money.loss : 0;
    const tpPct = P.tpD / P.entry, slPct = P.slD / P.entry;
    const net = tpPct - (P.how === 'now' ? s.takerFee : s.makerFee) - s.makerFee;
    P.needLev = net > 0 ? s.target / (s.margin * net) : Infinity;
    P.safeLev = Math.max(1, Math.min(20, Math.floor(1 / (slPct / 0.6 + s.mmr))));
    P.liqBeforeStop = d > 0 ? P.money.liq >= P.sl : P.money.liq <= P.sl;
    return P;
  }

  // ---------- plan kurma
  function buildPlan(side, x) {
    const { price, A1, A5, tick, s } = x, d = side === 'long' ? 1 : -1;
    const lv = side === 'long' ? x.sup : x.res, tg = side === 'long' ? x.res : x.sup;
    const maxD = Math.max(2.5 * A1, 0.7 * A5);
    let anchor = null, best = -1;
    for (const L of lv) {
      const dist = Math.abs(price - L.p);
      if (dist > maxD) break;
      const sc = L.strength / (1 + dist / A1);
      if (sc > best) { best = sc; anchor = L; }
    }
    let entry, how;
    if (anchor) { entry = anchor.p + d * tick; how = 'level'; }
    else { entry = price - d * 0.6 * A1; how = 'pullback'; }
    const book = side === 'long' ? (x.bid || price) : (x.ask || price);
    if ((entry - book) * d >= -0.15 * A1) { entry = book; how = 'now'; }
    entry = roundTick(entry, tick, d > 0 ? 'down' : 'up');

    const base = anchor && how === 'level' ? anchor.p : entry;
    let sl = base - d * Math.max(0.6 * A1, 2 * tick);
    for (const L of lv) {
      if ((base - L.p) * d > 0 && Math.abs(L.p - sl) < 0.5 * A1) sl = L.p - d * Math.max(0.4 * A1, 2 * tick);
    }
    const slD = clamp(Math.abs(entry - sl), Math.max(0.5 * A1, 2 * tick), Math.max(2.2 * A1, 0.8 * A5));
    sl = roundTick(entry - d * slD, tick, d > 0 ? 'down' : 'up');
    const slD2 = Math.abs(entry - sl);

    const cap = 1.3 * A1 * Math.sqrt(s.horizon);
    let tp = null, tgt = null, blocker = null;
    for (const L of tg) {
      const dist = (L.p - entry) * d - tick;
      if (dist <= 0) continue;
      if (dist >= 1.2 * slD2) { tp = L.p - d * tick; tgt = L; break; }
      if (!blocker && L.strength >= 2) blocker = L;
    }
    if (tp === null || (tp - entry) * d > cap) { tp = entry + d * clamp(1.5 * slD2, slD2, Math.max(cap, slD2)); tgt = null; }
    if ((tp - entry) * d < 4 * tick) tp = entry + d * 4 * tick;
    tp = roundTick(tp, tick, d > 0 ? 'down' : 'up');
    if (blocker && (blocker.p - entry) * d >= (tp - entry) * d) blocker = null;
    return finalize({ side, how, entry, tp, sl, anchor, tgt, blocker }, x);
  }
  function rangePlans(R, x) {
    const { tick, A1 } = x, w = R.w;
    const pad = Math.max(0.12 * w, 0.6 * A1);
    const L = { side: 'long', how: 'level', entry: roundTick(R.lo + 0.12 * w, tick, 'down'), sl: roundTick(R.lo - pad, tick, 'down'), tp: roundTick(R.lo + 0.65 * w, tick, 'down') };
    const S = { side: 'short', how: 'level', entry: roundTick(R.hi - 0.12 * w, tick, 'up'), sl: roundTick(R.hi + pad, tick, 'up'), tp: roundTick(R.hi - 0.65 * w, tick, 'up') };
    for (const P of [L, S]) {
      const dd = P.side === 'long' ? 1 : -1;
      if ((P.entry - (dd > 0 ? (x.bid || x.price) : (x.ask || x.price))) * dd >= 0) { P.entry = dd > 0 ? (x.bid || x.price) : (x.ask || x.price); P.how = 'now'; }
      finalize(P, x);
    }
    return { long: L, short: S };
  }

  // ---------- seans (ABD saati)
  function session(now) {
    let parts;
    try {
      parts = new Intl.DateTimeFormat('en-US', { timeZone: 'America/New_York', weekday: 'short', hour: 'numeric', minute: 'numeric', hourCycle: 'h23' })
        .formatToParts(new Date(now)).reduce((o, p) => (o[p.type] = p.value, o), {});
    } catch (e) { return null; }
    const m = (+parts.hour % 24) * 60 + +parts.minute, wd = parts.weekday;
    const weekend = wd === 'Sat' || wd === 'Sun';
    let key = 'gece';
    if (!weekend) {
      if (m >= 240 && m < 570) key = 'pre';
      else if (m >= 570 && m < 960) key = 'acik';
      else if (m >= 960 && m < 1200) key = 'after';
    } else key = 'haftasonu';
    let toOpen = null;
    if (key === 'pre' || (key === 'gece' && m < 570 && !weekend)) toOpen = 570 - m;
    if (toOpen !== null && toOpen > 180) toOpen = null;
    const label = { pre: 'Pre-market', acik: 'ABD seansı açık', after: 'After-hours', gece: 'Seans dışı (gece)', haftasonu: 'Hafta sonu' }[key];
    return { key, label, toOpen, toClose: key === 'acik' ? 960 - m : null };
  }

  // ---------- ana analiz
  function analyze(inp) {
    const s = Object.assign({}, DEFAULTS, inp.s || {});
    const k1 = inp.k1 || [], n = k1.length;
    if (n < 60) return { ready: false, need: 60 - n };
    const tick = inp.tick || 0.01, now = inp.now || Date.now();
    const lastBar = k1[n - 1];
    const partial = !inp.closedOnly && now - lastBar.t < 60000;
    const frac = partial ? clamp((now - lastBar.t) / 60000, 0.15, 1) : 1;
    const price = inp.price || lastBar.c;
    const c = k1.map(b => b.c);
    const A1arr = atr(k1, 14);
    const A1 = Math.max(partial ? A1arr[n - 2] : A1arr[n - 1], 2 * tick);
    const closed = partial ? k1.slice(0, n - 1) : k1;
    const k5 = aggregate(k1, 5);
    const A5 = k5.length >= 16 ? atr(k5, 14)[k5.length - 1] : A1 * 2.2;
    const e9 = ema(c, 9), e21 = ema(c, 21);
    const c5 = k5.map(b => b.c), e9_5 = ema(c5, 9), e21_5 = ema(c5, 21);
    const vw = vwap(k1.slice(-Math.min(n, 240)));
    const r1 = rsi(c, 14)[n - 1], r5 = rsi(c5, 14)[c5.length - 1];
    const er30 = efficiency(c, 30);
    const bbw = [];
    for (let i = Math.max(20, n - 200); i <= n; i++) {
      const seg = c.slice(i - 20, i), m = mean(seg);
      bbw.push(Math.sqrt(mean(seg.map(v => (v - m) ** 2))) / m);
    }
    const bbNow = bbw[bbw.length - 1], bbPct = bbw.filter(v => v < bbNow).length / bbw.length;
    const mom3 = (price - c[Math.max(0, n - 4)]) / A1;
    const maxBarA = Math.max(...k1.slice(-3).map(b => b.h - b.l)) / A1;
    const vMed = median(k1.slice(-61, -1).map(b => b.v)) || 1;
    const volNow = lastBar.v / frac / vMed;

    const T = 0.3 * clamp((e9[n - 1] - e21[n - 1]) / A1, -2, 2) / 2
      + 0.35 * clamp((e9_5[e9_5.length - 1] - e21_5[e21_5.length - 1]) / A5, -2, 2) / 2
      + 0.15 * clamp((price - vw.p) / (vw.sd || A5), -2, 2) / 2
      + 0.2 * clamp((e21[n - 1] - e21[Math.max(0, n - 7)]) / A1, -2, 2) / 2;
    const kf3 = klineFlow(k1, 3), kf10 = klineFlow(k1, 10);
    const tf = inp.trades && inp.trades.length ? tradeFlow(inp.trades, now) : null;
    let F = tf && tf.n60 >= 5 ? 0.5 * tf.f60 + 0.3 * kf3 + 0.2 * kf10 : 0.6 * kf3 + 0.4 * kf10;
    F = clamp(F * 2, -1, 1);
    const bk = inp.book ? bookStats(inp.book, price, tick) : null;
    const I = bk ? clamp(0.6 * bk.imb03 + 0.4 * bk.imb1, -1, 1) : 0;

    const range = findRange(closed, A1);
    const shock = Math.abs(mom3) > 4 || maxBarA > 3.2;
    let regime = range ? 'range' : 'chop';
    if (Math.abs(T) > 0.45 && er30 > 0.3) regime = T > 0 ? 'up' : 'down';
    const squeeze = bbPct < 0.12;

    const levels = buildLevels({ k1, k5, A1, tick, price, vw, range, bk, t24: inp.t24 });
    const K = L => L.kinds;
    const sig = levels.filter(L => L.strength >= 2 || K(L).rangeT || K(L).rangeD || K(L).alisDuvari || K(L).satisDuvari || K(L).vwap || K(L).h24 || K(L).l24);
    const sup = sig.filter(L => L.p < price - 0.05 * A1).sort((a, b) => b.p - a.p);
    const res = sig.filter(L => L.p > price + 0.05 * A1).sort((a, b) => a.p - b.p);
    const x = { price, A1, A5, tick, sup, res, s, bid: bk && bk.bid, ask: bk && bk.ask };
    const plans = { long: buildPlan('long', x), short: buildPlan('short', x), range: range ? rangePlans(range, x) : null };

    const z = vw.sd ? (price - vw.p) / vw.sd : 0;
    const dS = sup[0] ? price - sup[0].p : 2 * A1, dR = res[0] ? res[0].p - price : 2 * A1;
    const loc = (dR - dS) / (dR + dS || 1);
    const W = { up: [.35, .25, .1, .15, .15], down: [.35, .25, .1, .15, .15], range: [.08, .2, .1, .42, .2], chop: [.2, .3, .15, .2, .15] }[regime];
    const deriv = inp.deriv || {};
    const fundIn = deriv.nextFundingTime ? (deriv.nextFundingTime - now) / 60000 : null;
    function score(side, P) {
      const d = side === 'long' ? 1 : -1;
      let r = W[0] * T * d + W[1] * F * d + W[2] * I * d + W[3] * loc * d + W[4] * clamp((P.rrNet - 1) / 1.5, -1, 1);
      const zz = z * d;
      if (zz > 2) r -= Math.min(0.3, 0.15 * (zz - 1.5));
      if (zz < -2 && regime === 'range') r += 0.08;
      if ((d > 0 ? r1 : 100 - r1) > 78) r -= 0.1;
      if (shock) r -= mom3 * d > 0 ? 0.2 : 0.1;
      if (P.blocker) r -= Math.min(0.15, 0.05 * P.blocker.strength);
      if (bk) {
        const opp = (d > 0 ? bk.askWalls : bk.bidWalls).find(w => Math.abs(w.p - price) < 1.2 * A1);
        if (opp) r -= 0.08;
      }
      if (fundIn !== null && fundIn >= 0 && fundIn < 2) r -= 0.05;
      return clamp(Math.round(50 + 70 * r), 0, 100);
    }
    const scores = { long: score('long', plans.long), short: score('short', plans.short) };
    if (plans.range) { scores.rangeLong = score('long', plans.range.long); scores.rangeShort = score('short', plans.range.short); }

    const A = {
      ready: true, now, price, tick, A1, A5, partial,
      ind: { T, F, I, z, r1, r5, er30, bbPct, mom3, volNow, vw, kf3, kf10, e21: e21[n - 1] },
      regime, range, squeeze, shock, book: bk, tf, sup: sup.slice(0, 6), res: res.slice(0, 6),
      plans, scores, s, deriv, t24: inp.t24, session: session(now), fundIn,
      price1h: n > 61 ? c[n - 61] : null,
    };
    A.decision = decide(A);
    A.notes = contextNotes(A);
    return A;
  }

  // ---------- karar + metin
  function decide(A) {
    const { plans, scores, regime, range, price, tick, A1, ind, s } = A;
    const f = p => fmtP(p, tick);
    let action = 'wait', plan = null, weak = false;
    const L = plans.long, S = plans.short;
    if (A.shock) action = 'wait';
    else if (regime === 'range' && range) {
      const pos = (price - range.lo) / range.w;
      // bandın dışına taşmışsa (kırılım) kenardan ters işlem açma
      if (pos >= -0.02 && pos < 0.3 && scores.rangeLong >= 50 && plans.range.long.rrNet >= 1) { action = 'long'; plan = plans.range.long; }
      else if (pos <= 1.02 && pos > 0.7 && scores.rangeShort >= 50 && plans.range.short.rrNet >= 1) { action = 'short'; plan = plans.range.short; }
      else if (Math.max(plans.range.long.rrNet, plans.range.short.rrNet) >= 1) action = 'range';
    } else {
      const [side, P, sc] = scores.long >= scores.short ? ['long', L, scores.long] : ['short', S, scores.short];
      if (sc >= 62 && P.rrNet >= 1.1) { action = side; plan = P; }
      else if (sc >= 56 && P.rrNet >= 1.25) { action = side; plan = P; weak = true; }
    }

    const D = { action, plan, weak, why: [], warn: [], triggers: [], conf: 0 };
    const desc = L2 => (L2 ? levelDesc(L2) : '');
    const flowPct = Math.round(50 + 50 * clamp((ind.kf3 * 0.6 + ind.kf10 * 0.4), -1, 1));

    if (action === 'long' || action === 'short') {
      const P = plan, d = action === 'long' ? 1 : -1, word = action === 'long' ? 'LONG' : 'SHORT';
      const sc = P === plans.long || P === plans.short ? scores[action] : scores[action === 'long' ? 'rangeLong' : 'rangeShort'];
      D.conf = sc;
      const fromRange = !(P === plans.long || P === plans.short);
      D.headline = (weak ? 'Zayıf ' : '') + word + (fromRange ? (action === 'long' ? ' (range dibi)' : ' (range tepesi)') : '') + (P.how === 'now' ? ' — şimdi gir' : ' — limit ' + f(P.entry));
      D.sub = (P.how === 'now' ? `${f(P.entry)}'den gir (en iyi ${action === 'long' ? 'alış' : 'satış'} fiyatına limit). ` : `${f(P.entry)}'e limit ${action === 'long' ? 'alış' : 'satış'} koy. Dolunca `)
        + `TP ${f(P.tp)}, stop ${f(P.sl)}. ${s.lev}x · $${s.margin} ile ≈ ${signUsd(P.money.win)} / ${signUsd(P.money.loss)}.`;
      if (P.anchor && P.how !== 'pullback') D.why.push(`${f(P.anchor.p)} ${action === 'long' ? 'destek' : 'direnç'}: ${desc(P.anchor)}.`);
      if (regime === 'range' && range) D.why.push(`Son ${range.W} dk ${f(range.lo)}–${f(range.hi)} arasında gitgel (${range.top} tepe, ${range.bot} dip). ${action === 'long' ? 'Dipten al' : 'Tepeden sat'}.`);
      if (ind.T * d > 0.3) D.why.push(`Trend ${action === 'long' ? 'yukarı' : 'aşağı'}: 1 dk ve 5 dk ortalamalar ${action === 'long' ? 'yukarı' : 'aşağı'} bakıyor.`);
      else if (ind.T * d < -0.3) D.warn.push('Trende karşı işlem: hızlı ol, TP\'de inat etme, stop\'u kaydırma.');
      if (ind.F * d > 0.25) D.why.push(`Akış lehine: son dakikalarda taker ${action === 'long' ? 'alış' : 'satış'} ağırlıklı (alış payı %${flowPct}).`);
      else if (ind.F * d < -0.25) D.warn.push(`Akış ters: ${action === 'long' ? 'satıcılar' : 'alıcılar'} baskın (alış payı %${flowPct}). Emir dolunca ilk dakika sıkıntılı olabilir.`);
      if (ind.I * d > 0.25) D.why.push(`Emir defteri ${action === 'long' ? 'alıcı' : 'satıcı'} ağırlıklı (yakın bantta %${Math.round(Math.abs(ind.I) * 100)} fark).`);
      else if (ind.I * d < -0.25) D.warn.push(`Emir defteri ters tarafta ağır (%${Math.round(Math.abs(ind.I) * 100)}).`);
      if (ind.z * d > 2) D.warn.push(`VWAP'tan ${Math.abs(ind.z).toFixed(1)}σ uzak: kovalama, ${f(P.entry)} gelmezse girme.`);
      if (P.blocker) D.warn.push(`${f(P.blocker.p)} ara ${action === 'long' ? 'direnç' : 'destek'} (${desc(P.blocker)}): orada takılırsa yarısını kapat.`);
      if (P.tgt) D.why.push(`TP ${f(P.tp)}: ${f(P.tgt.p)} ${action === 'long' ? 'direncinin' : 'desteğinin'} hemen önü (${desc(P.tgt)}).`);
      D.why.push(`Risk/ödül 1:${P.rr.toFixed(1)} (komisyon sonrası 1:${P.rrNet.toFixed(1)}) · TP'ye tahmini ~${P.eta} dk.`);
      if (P.eta > s.horizon * 2) D.warn.push(`Bu oynaklıkta TP ${s.horizon} dk'da gelmez, ~${P.eta} dk sürebilir. Sabırlı ol ya da TP'yi yaklaştır.`);
      if (P.liqBeforeStop) D.warn.push(`${s.lev}x'te likidasyon (${f(P.money.liq)}) stop'tan önce geliyor! Kaldıracı en fazla ${P.safeLev}x yap.`);
      else if (P.needLev > s.lev * 1.15) D.warn.push(`$${s.target} hedef için ~${Math.ceil(P.needLev)}x gerekir; stop mesafesine göre güvenli üst sınır ${P.safeLev}x.`);
      if (P.how !== 'now') D.warn.push(`Emir ${s.fillBars} dk içinde dolmazsa iptal et; fiyat kaçtı demektir, kovalamayın.`);
      if (weak) D.warn.push('Sinyal zayıf: istersen yarım pozisyonla gir ya da bekle.');
      const opp = action === 'long' ? 'short' : 'long';
      if (scores[opp] < 35) D.warn.push(`Ters yöne (${opp.toUpperCase()}) girme: ${opp === 'short' ? 'yukarı pump' : 'aşağı dump'} riski yüksek, ${s.lev}x'te likidasyon ${f(plans[opp].money.liq)}.`);
    } else if (action === 'range') {
      const R = plans.range;
      D.conf = Math.max(scores.rangeLong, scores.rangeShort);
      D.headline = `RANGE — ${f(R.long.entry)} al / ${f(R.short.entry)} sat`;
      const pos = (price - range.lo) / range.w;
      const where = pos < 0.3 ? `Fiyat bandın dibinde (${f(price)}) ama akış/yapı henüz alım demiyor: long limiti bekliyor, kovalama.` : pos > 0.7 ? `Fiyat bandın tepesinde (${f(price)}) ama satıcı henüz yok: short limiti bekliyor.` : `Fiyat ortada (${f(price)}): ortadan girme, kenarlara limit koy.`;
      D.sub = `Son ${range.W} dk ${f(range.lo)}–${f(range.hi)} arasında gitgel. ${where}`;
      D.why.push(`Long: ${f(R.long.entry)} limit → TP ${f(R.long.tp)}, stop ${f(R.long.sl)} (≈ ${signUsd(R.long.money.win)} / ${signUsd(R.long.money.loss)}).`);
      D.why.push(`Short: ${f(R.short.entry)} limit → TP ${f(R.short.tp)}, stop ${f(R.short.sl)} (≈ ${signUsd(R.short.money.win)} / ${signUsd(R.short.money.loss)}).`);
      D.why.push(`${range.top} tepe, ${range.bot} dip; yön verimliliği ${(range.er * 100).toFixed(0)}% (düşük = yatay).`);
      D.warn.push('Biri dolunca diğerini iptal et. Bant dışına 1 dk kapanış gelirse range bitti: stop\'a güven, tekrar girme.');
      if (A.squeeze) D.warn.push('Bant daralıyor (sıkışma): kırılım yakın olabilir, stop\'suz durma.');
    } else {
      D.conf = Math.max(scores.long, scores.short);
      if (A.shock) {
        const pct = (ind.mom3 * A1 / price * 100);
        D.headline = 'BEKLE — sert hareket var';
        D.sub = `Son 3 dk'da %${Math.abs(pct).toFixed(2)} ${pct > 0 ? 'yükseliş' : 'düşüş'} (normalin ${Math.abs(ind.mom3).toFixed(1)} katı). ${pct > 0 ? 'Roketin tepesinden alınmaz' : 'Düşen bıçak tutulmaz'}; 2-3 mum otursun.`;
      } else {
        const nS = A.sup[0], nR = A.res[0];
        D.headline = 'BEKLE — net fırsat yok';
        if (nS && nR && Math.abs((price - nS.p) - (nR.p - price)) < 0.5 * Math.min(price - nS.p, nR.p - price) + A1 * 0.5)
          D.sub = `Fiyat ${f(nS.p)} destek ile ${f(nR.p)} direncin ortasında; iki yön de kötü risk/ödül.`;
        else if (Math.sign(ind.T) !== Math.sign(ind.F) && Math.abs(ind.T) > 0.2 && Math.abs(ind.F) > 0.2)
          D.sub = `Sinyaller çelişiyor: trend ${ind.T > 0 ? 'yukarı' : 'aşağı'} ama akış ${ind.F > 0 ? 'alıcı' : 'satıcı'} tarafta.`;
        else D.sub = `Long puanı ${scores.long}, short puanı ${scores.short}: ikisi de giriş eşiğinin (62) altında.`;
      }
      const strong = (arr, d) => arr.find(L => L.strength >= 3 && Math.abs(L.p - price) >= 0.5 * A1) || arr[0];
      const nR = strong(A.res), nS = strong(A.sup);
      if (nR) {
        const e = roundTick(nR.p + tick, tick, 'up'), nxt = A.res.find(L => L.p > e + 2 * A1 && L.strength >= 2);
        const tp = roundTick(nxt ? nxt.p - tick : e + 2 * A1, tick, 'down');
        D.triggers.push(`${f(e)} üstünde 1 dk kapanış + hacim → LONG, hedef ${f(tp)}, stop ${f(nR.p - 0.7 * A1)}.`);
      }
      if (nS) {
        const e = roundTick(nS.p - tick, tick, 'down'), nxt = A.sup.find(L => L.p < e - 2 * A1 && L.strength >= 2);
        const tp = roundTick(nxt ? nxt.p + tick : e - 2 * A1, tick, 'up');
        D.triggers.push(`${f(e)} altında 1 dk kapanış → SHORT, hedef ${f(tp)}, stop ${f(nS.p + 0.7 * A1)}.`);
      }
      if (nS && price - nS.p > 0.6 * A1) D.triggers.push(`Geri çekilip ${f(nS.p)}'e değer ve tutunursa (alıcı akışıyla) LONG düşün.`);
      if (A.squeeze) D.warn.push('Bollinger sıkıştı: büyük hareket yakın, yön belli değil. Kırılımı bekle, tahmin etme.');
    }
    if (action !== 'short' && !A.shock && ind.F > 0.45 && ind.T > 0.2) D.warn.push(`Short düşünme: alıcı baskısı güçlü, pump gelirse ${s.lev}x short'ta likidasyon ${f(plans.short.money.liq)}.`);
    if (action !== 'long' && !A.shock && ind.F < -0.45 && ind.T < -0.2) D.warn.push(`Long için acele etme: satış baskısı güçlü, ${s.lev}x long'ta likidasyon ${f(plans.long.money.liq)}.`);
    D.key = action + ':' + (plan ? plan.side + '@' + plan.entry : action === 'range' ? plans.range.long.entry + '/' + plans.range.short.entry : '');
    return D;
  }

  function contextNotes(A) {
    const N = [], { deriv: dv, s, tick, A1, price } = A, f = p => fmtP(p, tick);
    const ss = A.session;
    if (ss) {
      if (ss.key === 'acik') N.push(`ABD seansı açık: hacim ve oynaklık yüksek. Stop'suz girme.${ss.toClose < 20 ? ` Kapanışa ${ss.toClose} dk.` : ''}`);
      else if (ss.key === 'pre') N.push('Pre-market: likidite ince, fitiller sert olabilir.');
      else if (ss.key === 'after' || ss.key === 'gece') N.push('Seans dışı: dayanak hisse yavaş; perp çoğu zaman range çizer.');
      else N.push('Hafta sonu: dayanak hisse kapalı; açılışta gap riski var.');
      if (ss.toOpen !== null && ss.toOpen <= 45) N.push(`ABD açılışına ${ss.toOpen} dk: açılışta sert ve iki yönlü hareket gelir. Açılıştan 1-2 dk önce pozisyonu küçült.`);
    }
    const exp = A1 * Math.sqrt(s.horizon) * 0.8, exp$ = s.margin * s.lev * exp / price;
    N.push(`Bu oynaklıkta ${s.horizon} dk'da tipik hareket ±${f(exp)} (%${(exp / price * 100).toFixed(2)}) → ${s.lev}x · $${s.margin} ile ≈ ${fmtUsd(exp$)}.${exp$ < s.target * 0.6 ? ` $${s.target} hedef bu hızda ${Math.ceil(s.horizon * (s.target / exp$) ** 2)} dk sürer; ya sabır ya küçük hedef.` : ''}`);
    const fee = s.margin * s.lev * (s.makerFee + s.takerFee);
    N.push(`Komisyon: ${s.lev}x · $${s.margin} = $${s.margin * s.lev} pozisyon; her al-sat ≈ ${fmtUsd(s.margin * s.lev * 2 * s.makerFee)} (limit) – ${fmtUsd(fee)} (stop'la çıkış). Çok küçük hedefleri komisyon yer.`);
    if (Number.isFinite(dv.funding)) {
      const r = dv.funding, cost = s.margin * s.lev * Math.abs(r);
      const mm = A.fundIn !== null ? Math.max(0, Math.round(A.fundIn)) : null;
      if (Math.abs(r) >= 0.0001) N.push(`Funding %${(r * 100).toFixed(4)}: ${r > 0 ? 'long\'lar öder' : 'short\'lar öder'} (${fmtUsd(cost)}/8s)${mm !== null ? `, ${mm} dk sonra` : ''}.`);
      else if (mm !== null && mm < 5) N.push(`Funding ${mm} dk sonra (oran ~0, etkisi yok).`);
    }
    if (dv.mark && dv.index) {
      const b = (dv.mark - dv.index) / dv.index * 100;
      if (Math.abs(b) > 0.15) N.push(`Perp endeksin %${Math.abs(b).toFixed(2)} ${b > 0 ? 'üstünde (primli)' : 'altında (iskontolu)'}: zamanla endekse doğru çekilme eğilimi.`);
    }
    if (dv.oiHist && dv.oiHist.length > 12) {
      const h = dv.oiHist, a = h[h.length - 13].oi, b = h[h.length - 1].oi;
      const ch = (b - a) / a * 100;
      if (Math.abs(ch) >= 2) {
        const up = A.price1h ? price > A.price1h : A.ind.T > 0;
        N.push(`Açık pozisyon 1 saatte %${ch > 0 ? '+' : ''}${ch.toFixed(1)}: ` + (ch > 0 ? (up ? 'yeni long\'lar giriyor, yükseliş taze para ile.' : 'yeni short\'lar giriyor; ani yukarı fitil (short squeeze) riski birikiyor.') : (up ? 'yükseliş short kapanmasından (squeeze), devamı zayıf olabilir.' : 'düşüş long kapanmasından; tasfiye bitince tepki gelebilir.')));
      }
    }
    if (Number.isFinite(dv.lsr)) {
      const pl = dv.lsr / (1 + dv.lsr) * 100;
      if (dv.lsr >= 1.8) N.push(`Hesapların %${pl.toFixed(0)}'i long: kalabalık taraf genelde avlanır, aşağı fitil (long likidasyonu) riski.`);
      else if (dv.lsr <= 0.65) N.push(`Hesapların %${(100 - pl).toFixed(0)}'i short: yukarı squeeze riski.`);
    }
    if (A.ind.volNow > 2.5) N.push(`Hacim patlaması: bu dakika normalin ${A.ind.volNow.toFixed(1)} katı.`);
    if (A.book && A.book.spread > 3 * tick) N.push(`Spread geniş (${f(A.book.spread)}): piyasa emri pahalı, limit kullan.`);
    return N;
  }

  // ---------- pozisyon danışmanı
  function advise(A, pos) {
    const { tick, price, A1, s } = A, f = p => fmtP(p, tick);
    const d = pos.side === 'long' ? 1 : -1;
    const notional = pos.margin * pos.lev, qty = notional / pos.entry;
    const pnl = qty * (price - pos.entry) * d - notional * s.takerFee * 2;
    const liq = liqPrice(pos.side, pos.entry, pos.lev, s.mmr);
    const rk = pos.side === 'long' ? 'rangeLong' : 'rangeShort';
    const sc = A.regime === 'range' && A.scores[rk] != null ? Math.max(A.scores[pos.side], A.scores[rk]) : A.scores[pos.side];
    const fav = pos.side === 'long' ? A.res : A.sup, adv = pos.side === 'long' ? A.sup : A.res;
    const tgt = fav.find(L => (L.p - price) * d > 0.8 * A1);
    const guard = adv[0];
    const stop = guard ? roundTick(guard.p - d * Math.max(0.6 * A1, 2 * tick), tick) : roundTick(price - d * 1.2 * A1, tick);
    const tp = tgt ? roundTick(tgt.p - d * tick, tick) : roundTick(price + d * 1.5 * A1, tick);
    const L = [];
    let head;
    const liqDist = Math.abs(price - liq), roe = pnl / pos.margin;
    if ((price - stop) * d <= 0) head = 'KAPAT — kurgu bozuldu';
    else if (roe <= -0.4 && sc < 65) head = 'ZARARI KES — likidasyona yürüyor';
    else if (pnl >= s.target) head = 'KÂR AL — hedefe geldin';
    else if (sc >= 60) head = 'TUT';
    else if (sc <= 40 && pnl > 0) head = 'KÂRI CEBE KOY — piyasa dönüyor';
    else if (sc <= 40) head = 'ZARARI KÜÇÜLT — piyasa ters';
    else head = 'TUT ama stop şart';
    L.push(`Şu an ${signUsd(pnl)} (ROE %${(pnl / pos.margin * 100).toFixed(1)}). Likidasyon ≈ ${f(liq)}.`);
    if (head.startsWith('KAPAT')) L.push(`Fiyat ${guard ? f(guard.p) + ' seviyesinin' : 'stop bölgesinin'} ${d > 0 ? 'altına' : 'üstüne'} geçti. Umutla bekleme, çık; sonra yeni kurulum ara.`);
    else {
      L.push(`TP: ${f(tp)}${tgt ? ` (${levelDesc(tgt)})` : ''} · Stop: ${f(stop)}${guard ? ` (${f(guard.p)} ${d > 0 ? 'altı' : 'üstü'})` : ''}.`);
      if (pnl < 0) {
        const back = Math.abs(pos.entry - price), mins = Math.round((back / (0.8 * A1)) ** 2);
        L.push(`Girişe (${f(pos.entry)}) dönmesi için ${f(back)} lazım; bu oynaklıkta tipik ~${mins} dk${mins > 60 ? ', yani uzun bekleyiş' : ''}. Stop ${f(stop)}'u kırarsa zarar ≈ ${signUsd(qty * (stop - pos.entry) * d - notional * s.takerFee * 2)}.`);
      }
      if (head.startsWith('ZARARI KES')) L.push(`Marjinin %${Math.round(-roe * 100)}'ü gitti ve ${pos.side.toUpperCase()} puanı ${sc}/100. Ya şimdi kapat ya da en geç stop ${f(stop)}'ta çık; marjin ekleyip ortalama düşürme.`);
      if (head.startsWith('KÂR AL')) L.push(`$${s.target} hedefin geçti. Hepsini ya da yarısını kapat, kalanın stop'unu girişe (${f(pos.entry)}) çek.`);
      if (head.startsWith('KÂRI')) L.push(`${pos.side.toUpperCase()} puanı ${sc}/100'e düştü. En azından yarısını kapat, stop'u girişe çek.`);
      if (head.startsWith('ZARARI')) L.push(`${pos.side.toUpperCase()} puanı ${sc}/100. Stop ${f(stop)} yoksa hemen koy; kırarsa çık, ortalama düşürme.`);
      if (head === 'TUT') L.push(`${pos.side.toUpperCase()} puanı ${sc}/100: akış ve yapı hâlâ lehine.`);
    }
    if (liqDist < 1.5 * A.A5) L.push(`Likidasyona ${f(liqDist)} var — bu oynaklıkta çok yakın! Kaldıracı düşür ya da marjin ekle.`);
    return { head, lines: L, pnl, liq, tp, stop };
  }

  // ---------- simülasyon (geçmiş test + sinyal karnesi)
  function simulate(o, bars, opt) {
    const d = o.side === 'long' ? 1 : -1, tick = opt.tick || 0.01;
    let filled = -1;
    for (let i = 0; i < bars.length; i++) {
      const b = bars[i];
      if (filled < 0) {
        if (i >= opt.fillBars) return { res: 'nofill' };
        const hit = o.how === 'now' || (d > 0 ? b.l <= o.entry - tick : b.h >= o.entry + tick);
        if (!hit) continue;
        filled = i;
        if (d > 0 ? b.l <= o.sl : b.h >= o.sl) return { res: 'sl', fillAt: i, bars: 0, px: o.sl };
        continue;
      }
      if (d > 0 ? b.l <= o.sl : b.h >= o.sl) return { res: 'sl', fillAt: filled, bars: i - filled, px: o.sl };
      if (d > 0 ? b.h >= o.tp : b.l <= o.tp) return { res: 'tp', fillAt: filled, bars: i - filled, px: o.tp };
      if (i - filled >= opt.maxBars) return { res: 'time', fillAt: filled, bars: i - filled, px: b.c };
    }
    if (filled < 0) return { res: bars.length >= opt.fillBars ? 'nofill' : 'open' };
    return { res: 'running', fillAt: filled };
  }
  function pnlOf(o, r, s) {
    const d = o.side === 'long' ? 1 : -1, notional = s.margin * s.lev, qty = notional / o.entry;
    const feeIn = notional * (o.how === 'now' ? s.takerFee : s.makerFee);
    const feeOut = qty * r.px * (r.res === 'tp' ? s.makerFee : s.takerFee);
    return qty * (r.px - o.entry) * d - feeIn - feeOut;
  }
  function backtest(k1, sIn, tick, step) {
    const s = Object.assign({}, DEFAULTS, sIn || {}), win = 240, trades = [];
    step = step || 1;
    let i = win;
    while (i < k1.length - 1) {
      const A = analyze({ k1: k1.slice(i - win + 1, i + 1), tick, s, now: k1[i].t + 60000, closedOnly: true });
      const D = A.decision;
      let orders = [];
      if (D.action === 'long' || D.action === 'short') orders = [D.plan];
      else if (D.action === 'range') orders = [A.plans.range.long, A.plans.range.short];
      if (!orders.length) { i += step; continue; }
      const fut = k1.slice(i + 1, i + 2 + s.fillBars + s.maxBars);
      let best = null;
      for (const o of orders) {
        const r = simulate(o, fut, { fillBars: s.fillBars, maxBars: s.maxBars, tick });
        if (r.res === 'nofill' || r.res === 'open' || r.res === 'running') continue;
        if (!best || r.fillAt < best.r.fillAt) best = { o, r };
      }
      if (!best) { i += step; continue; }
      trades.push({ t: k1[i].t, side: best.o.side, entry: best.o.entry, res: best.r.res, bars: best.r.bars, pnl: pnlOf(best.o, best.r, s), kind: D.action });
      i += 2 + best.r.fillAt + best.r.bars;
    }
    const w = trades.filter(t => t.pnl > 0).length;
    let eq = 0, peak = 0, dd = 0;
    for (const t of trades) { eq += t.pnl; peak = Math.max(peak, eq); dd = Math.min(dd, eq - peak); }
    return {
      trades, n: trades.length, wins: w, winRate: trades.length ? w / trades.length : 0,
      net: sum(trades.map(t => t.pnl)), avgBars: trades.length ? mean(trades.map(t => t.bars)) : 0,
      maxDD: dd, hours: (k1.length - win) / 60,
      tp: trades.filter(t => t.res === 'tp').length, sl: trades.filter(t => t.res === 'sl').length, time: trades.filter(t => t.res === 'time').length,
    };
  }

  return {
    DEFAULTS, analyze, advise, simulate, pnlOf, backtest, session, money, liqPrice,
    roundTick, fmtP, fmtUsd, signUsd, decimals, levelDesc,
    _: { ema, atr, rsi, vwap, efficiency, aggregate, pivots, findRange, bookStats, klineFlow, tradeFlow },
  };
});
