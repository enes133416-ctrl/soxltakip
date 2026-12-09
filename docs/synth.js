/* Demo ve testler için sentetik SOXL verisi (range + trend + sıçrama bölümleri). */
(function (root, factory) {
  const M = factory();
  if (typeof module === 'object' && module.exports) module.exports = M;
  else root.Synth = M;
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';
  function rng(seed) {
    let a = seed >>> 0;
    return () => { a |= 0; a = (a + 0x6D2B79F5) | 0; let t = Math.imul(a ^ (a >>> 15), 1 | a); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
  }
  function gauss(r) { let u = 0, v = 0; while (!u) u = r(); while (!v) v = r(); return Math.sqrt(-2 * Math.log(u)) * Math.cos(2 * Math.PI * v); }

  // n adet 1 dk mum; her mum 6 alt adımdan üretilir
  function klines(n, opt) {
    opt = opt || {};
    const r = rng(opt.seed || 7), tick = 0.01;
    let p = opt.start || 30.8, t = (opt.endT || Date.now()) - n * 60000;
    t = Math.floor(t / 60000) * 60000;
    const out = [];
    let regime = 'range', left = 0, center = p, drift = 0;
    for (let i = 0; i < n; i++) {
      if (left-- <= 0) {
        const x = r();
        regime = x < 0.45 ? 'range' : x < 0.85 ? 'trend' : 'spike';
        left = regime === 'range' ? 60 + Math.floor(r() * 90) : regime === 'trend' ? 20 + Math.floor(r() * 40) : 3;
        center = p; drift = (r() < 0.5 ? -1 : 1) * (0.004 + r() * 0.01);
      }
      const o = p;
      let h = o, l = o, v = 0, tb = 0;
      for (let k = 0; k < 6; k++) {
        let dp = gauss(r) * 0.012;
        if (regime === 'range') dp += (center - p) * 0.05;
        if (regime === 'trend') dp += drift / 6 * 1.2;
        if (regime === 'spike') dp += drift * 2.5 / 6;
        p = Math.max(1, p + dp);
        h = Math.max(h, p); l = Math.min(l, p);
        const vol = 400 + r() * 900 + Math.abs(dp) * 60000;
        v += vol; tb += vol * (dp > 0 ? 0.6 + r() * 0.2 : 0.25 + r() * 0.2);
      }
      const R = x => Math.round(x / tick) * tick;
      out.push({ t: t + i * 60000, o: +R(o).toFixed(2), h: +R(h).toFixed(2), l: +R(l).toFixed(2), c: +R(p).toFixed(2), v, tb });
    }
    return out;
  }
  function book(price, seed) {
    const r = rng(seed || 3), bids = [], asks = [];
    for (let i = 1; i <= 300; i++) {
      const bq = 80 + r() * 600 + (i % 37 === 0 ? 4000 + r() * 4000 : 0);
      const aq = 80 + r() * 600 + (i % 29 === 0 ? 4000 + r() * 4000 : 0);
      bids.push([+(price - i * 0.01).toFixed(2), bq]);
      asks.push([+(price + i * 0.01).toFixed(2), aq]);
    }
    return { bids, asks };
  }
  return { klines, book, rng };
});
