/* SOXL Akıl Hocası — veri katmanı (Binance REST + WebSocket) ve arayüz. */
{
  const E = window.Engine;
  const SYM = 'SOXLUSDT', sym = SYM.toLowerCase();
  // Tabletteki uygulama /hoca/ altında sunarsa veriyi uygulama aktarır (CORS derdi yok);
  // GitHub Pages gibi başka bir yerden açılırsa doğrudan Binance denenir.
  const VIA_APP = /^\/hoca(\/|$)/.test(location.pathname);
  const REST = VIA_APP ? '/hoca/fapi' : 'https://fapi.binance.com';
  const WS_URL = `wss://fstream.binance.com/stream?streams=${sym}@aggTrade/${sym}@kline_1m/${sym}@depth20@500ms/${sym}@markPrice@1s`;
  const qs = new URLSearchParams(location.search);
  const DEMO = qs.has('demo');
  const $ = id => document.getElementById(id);
  const esc = v => String(v).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const store = {
    get(k, d) { try { const v = localStorage.getItem('akilhocasi.' + k); return v ? JSON.parse(v) : d; } catch (e) { return d; } },
    set(k, v) { try { localStorage.setItem('akilhocasi.' + k, JSON.stringify(v)); } catch (e) { /* yok say */ } },
  };

  let S = Object.assign({}, E.DEFAULTS, store.get('settings', {}), { sound: false, wake: false }, store.get('prefs', {}));
  const st = {
    k1: [], restBook: null, wsBook: null, trades: [], deriv: {}, t24: null, tick: 0.01, last: null,
    wsState: 'kapalı', lastMsg: 0, restErr: null, A: null, shown: null, cand: null, candN: 0, pin: null,
    bt: null, log: store.get('log2', []), pos: store.get('pos', null), ws: null, wsRetry: 0,
  };
  if (qs.has('debug')) window.__hoca = st;
  const f = p => E.fmtP(p, st.tick);
  const hhmm = t => new Date(t).toLocaleTimeString('tr-TR', { hour: '2-digit', minute: '2-digit' });
  const hhmmss = t => new Date(t).toLocaleTimeString('tr-TR', { hour: '2-digit', minute: '2-digit', second: '2-digit' });

  // ---------------- veri: REST
  async function j(path) {
    const ctl = new AbortController(), to = setTimeout(() => ctl.abort(), 9000);
    try {
      const r = await fetch(REST + path, { signal: ctl.signal, cache: 'no-store' });
      if (!r.ok) {
        let msg = 'HTTP ' + r.status;
        try { const b = await r.json(); if (b && b.msg) msg += ' — ' + b.msg; } catch (e) { /* gövde yok */ }
        throw new Error(msg);
      }
      return await r.json();
    } finally { clearTimeout(to); }
  }
  const parseK = a => ({ t: a[0], o: +a[1], h: +a[2], l: +a[3], c: +a[4], v: +a[5], tb: +a[9] });
  function mergeK(b) {
    const k = st.k1, L = k[k.length - 1];
    if (L && L.t === b.t) k[k.length - 1] = b;
    else if (!L || b.t > L.t) { k.push(b); if (k.length > 1500) k.shift(); }
    else { const i = k.findIndex(x => x.t === b.t); if (i >= 0) k[i] = b; }
  }
  function detectTick(levels) {
    let m = Infinity;
    for (let i = 1; i < Math.min(levels.length, 60); i++) { const d = Math.abs(levels[i][0] - levels[i - 1][0]); if (d > 1e-9 && d < m) m = d; }
    if (Number.isFinite(m)) st.tick = +m.toPrecision(2);
  }
  async function loadKlines(limit) {
    const a = await j(`/fapi/v1/klines?symbol=${SYM}&interval=1m&limit=${limit}`);
    if (limit >= 500) st.k1 = a.map(parseK); else a.map(parseK).forEach(mergeK);
  }
  async function loadDepth() {
    const d = await j(`/fapi/v1/depth?symbol=${SYM}&limit=500`);
    st.restBook = { bids: d.bids.map(x => [+x[0], +x[1]]), asks: d.asks.map(x => [+x[0], +x[1]]), t: Date.now() };
    detectTick(st.restBook.asks);
  }
  async function loadPremium() {
    const p = await j(`/fapi/v1/premiumIndex?symbol=${SYM}`);
    Object.assign(st.deriv, { mark: +p.markPrice, index: +p.indexPrice, funding: +p.lastFundingRate, nextFundingTime: +p.nextFundingTime });
  }
  async function load24() {
    const t = await j(`/fapi/v1/ticker/24hr?symbol=${SYM}`);
    st.t24 = { high: +t.highPrice, low: +t.lowPrice, pct: +t.priceChangePercent, chg: +t.priceChange, vol: +t.quoteVolume };
  }
  async function loadDeriv() {
    const tasks = [
      j(`/futures/data/openInterestHist?symbol=${SYM}&period=5m&limit=30`).then(a => { st.deriv.oiHist = a.map(x => ({ t: +x.timestamp, oi: +x.sumOpenInterest, usd: +x.sumOpenInterestValue })); }),
      j(`/futures/data/globalLongShortAccountRatio?symbol=${SYM}&period=5m&limit=1`).then(a => { if (a[0]) st.deriv.lsr = +a[0].longShortRatio; }),
      j(`/futures/data/topLongShortPositionRatio?symbol=${SYM}&period=5m&limit=1`).then(a => { if (a[0]) st.deriv.topLsr = +a[0].longShortRatio; }),
      j(`/futures/data/takerlongshortRatio?symbol=${SYM}&period=5m&limit=1`).then(a => { if (a[0]) st.deriv.taker = +a[0].buySellRatio; }),
    ];
    await Promise.allSettled(tasks);
  }

  // ---------------- veri: WebSocket
  function connectWS() {
    if (DEMO) return;
    try { st.ws = new WebSocket(WS_URL); } catch (e) { st.wsState = 'hata'; return; }
    st.wsState = 'bağlanıyor';
    st.ws.onopen = () => { st.wsState = 'canlı'; st.wsRetry = 0; };
    st.ws.onmessage = ev => {
      let m; try { m = JSON.parse(ev.data); } catch (e) { return; }
      const d = m.data, s = m.stream || '';
      st.lastMsg = Date.now();
      if (s.endsWith('@aggTrade')) {
        st.trades.push({ t: d.T, p: +d.p, q: +d.q, m: d.m });
        st.last = +d.p;
        if (st.trades.length > 4000 || (st.trades.length && st.trades[0].t < Date.now() - 300000)) {
          const cut = Date.now() - 300000; st.trades = st.trades.filter(x => x.t >= cut);
        }
      } else if (s.includes('@kline')) {
        const k = d.k; mergeK({ t: k.t, o: +k.o, h: +k.h, l: +k.l, c: +k.c, v: +k.v, tb: +k.V });
        if (!st.last) st.last = +k.c;
      } else if (s.includes('@depth')) {
        st.wsBook = { bids: d.b.map(x => [+x[0], +x[1]]), asks: d.a.map(x => [+x[0], +x[1]]), t: Date.now() };
      } else if (s.includes('@markPrice')) {
        Object.assign(st.deriv, { mark: +d.p, index: +d.i, funding: +d.r, nextFundingTime: +d.T });
      }
    };
    st.ws.onclose = () => {
      st.wsState = 'koptu';
      const wait = Math.min(30000, 1000 * 2 ** st.wsRetry++);
      setTimeout(connectWS, wait);
    };
    st.ws.onerror = () => { try { st.ws.close(); } catch (e) { /* zaten kapalı */ } };
  }
  // derin REST defteri + canlı ilk 20 kademe
  function bookView() {
    const R = st.restBook, W = st.wsBook;
    if (!R && !W) return null;
    if (!W || Date.now() - W.t > 5000) return R;
    if (!R) return W;
    const minB = W.bids[W.bids.length - 1][0], maxA = W.asks[W.asks.length - 1][0];
    return { bids: W.bids.concat(R.bids.filter(x => x[0] < minB)), asks: W.asks.concat(R.asks.filter(x => x[0] > maxA)) };
  }

  // ---------------- demo verisi
  function startDemo() {
    const now = Date.now();
    st.k1 = Synth.klines(1500, { seed: 4 + (now / 86400000 | 0) % 50, endT: now + 60000 });
    const r = Synth.rng(now & 0xffff);
    const p0 = st.k1[st.k1.length - 1].c;
    st.restBook = Object.assign(Synth.book(p0, 5), { t: now });
    st.deriv = { mark: p0, index: p0 * 1.0006, funding: 0.0001, nextFundingTime: now + 9500000, lsr: 1.9, taker: 1.1 };
    st.t24 = { high: Math.max(...st.k1.slice(-1440).map(b => b.h)), low: Math.min(...st.k1.slice(-1440).map(b => b.l)), pct: -2.1, chg: -0.6 };
    setInterval(() => {
      const t = Date.now(), m = Math.floor(t / 60000) * 60000, L = st.k1[st.k1.length - 1];
      const p = Math.round((L.c + (r() - 0.5) * 0.03) * 100) / 100;
      const q = 50 + r() * 400, buy = p >= L.c;
      if (L.t === m) { L.h = Math.max(L.h, p); L.l = Math.min(L.l, p); L.c = p; L.v += q; L.tb += buy ? q : 0; }
      else mergeK({ t: m, o: L.c, h: Math.max(L.c, p), l: Math.min(L.c, p), c: p, v: q, tb: buy ? q : 0 });
      st.last = p; st.trades.push({ t, p, q, m: !buy }); st.lastMsg = t;
      st.trades = st.trades.filter(x => x.t > t - 300000);
      if (t - st.restBook.t > 10000) st.restBook = Object.assign(Synth.book(p, t & 0xff), { t });
      st.deriv.mark = p; st.deriv.index = p * 1.0006;
    }, 1000);
    st.wsState = 'demo';
  }

  // ---------------- analiz döngüsü
  function evaluate(force) {
    if (st.k1.length < 60) { render(); return; }
    const now = Date.now();
    const A = E.analyze({ k1: st.k1.slice(-300), book: bookView(), trades: st.trades, deriv: st.deriv, t24: st.t24, tick: st.tick, s: S, price: st.last || st.k1[st.k1.length - 1].c, now });
    st.A = A;
    if (!A.ready) { render(); return; }
    const D = A.decision;
    if (!st.shown || force || D.key === st.shown.key) { if (st.shown && st.shown.key !== D.key) onChange(D); st.shown = D; st.cand = null; }
    else {
      if (st.cand === D.key) st.candN++; else { st.cand = D.key; st.candN = 1; }
      if (st.candN >= 3) { onChange(D); st.shown = D; st.cand = null; }
    }
    if (st.pin && (now - st.pin.at > 60000 || A.shock)) st.pin = null;
    resolveLog();
    render();
  }
  function onChange(D) {
    if (D.action !== 'wait') { logSignal(D); if (S.sound) beep(D.action); }
  }
  function ordersOf(D, A) {
    if (D.action === 'long' || D.action === 'short') return [D.plan];
    if (D.action === 'range') return [A.plans.range.long, A.plans.range.short];
    return [];
  }
  function logSignal(D, A) {
    A = A || st.A;
    const orders = ordersOf(D, A);
    if (!orders.length) return;
    // Geçmiş testteki gibi aynı anda tek işlem: sonucu beklenen bir sinyal varken yenisini yazma.
    if (st.log.some(L => L.status === 'bekliyor')) return;
    st.log.unshift({
      t: Date.now(), key: D.key, action: D.action, head: D.headline, conf: D.conf, status: 'bekliyor',
      orders: orders.map(o => ({ side: o.side, how: o.how, entry: o.entry, tp: o.tp, sl: o.sl })), s: { margin: S.margin, lev: S.lev, makerFee: S.makerFee, takerFee: S.takerFee },
    });
    st.log = st.log.slice(0, 80);
    store.set('log2', st.log);
  }
  function resolveLog() {
    let changed = false;
    for (const L of st.log) {
      if (L.status !== 'bekliyor') continue;
      const m0 = Math.floor(L.t / 60000) * 60000;
      const bars = st.k1.filter(b => b.t > m0 && b.t + 60000 <= Date.now());
      if (!bars.length) continue;
      let best = null;
      for (const o of L.orders) {
        const r = E.simulate(o, bars, { fillBars: S.fillBars, maxBars: S.maxBars, tick: st.tick });
        if (r.res === 'open' || r.res === 'running') { best = best || { o, r }; continue; }
        if (r.res === 'nofill') continue;
        if (!best || best.r.res === 'open' || best.r.res === 'running' || r.fillAt < best.r.fillAt) best = { o, r };
      }
      if (!best) { if (bars.length >= S.fillBars) { L.status = 'dolmadı'; changed = true; } continue; }
      if (best.r.res === 'open' || best.r.res === 'running') continue;
      L.status = best.r.res; L.side = best.o.side; L.pnl = E.pnlOf(best.o, best.r, Object.assign({}, S, L.s)); L.mins = best.r.bars;
      changed = true;
    }
    if (changed) store.set('log2', st.log);
  }

  // ---------------- geçmiş test (Web Worker, yoksa ana iş parçacığı)
  let worker = null;
  function runBacktest() {
    if (st.k1.length < 400) return;
    const payload = { k1: st.k1.slice(0, -1), s: S, tick: st.tick };
    const done = bt => { st.bt = bt; renderBt(); };
    try {
      if (!worker) {
        worker = new Worker('bt-worker.js');
        worker.onmessage = e => done(e.data);
        worker.onerror = () => { worker = null; setTimeout(() => done(E.backtest(payload.k1, payload.s, payload.tick, 2)), 50); };
      }
      worker.postMessage(payload);
    } catch (e) { setTimeout(() => done(E.backtest(payload.k1, payload.s, payload.tick, 2)), 50); }
  }

  // ---------------- ses + ekran kilidi
  let actx = null, wakeLock = null;
  function beep(kind) {
    try {
      actx = actx || new (window.AudioContext || window.webkitAudioContext)();
      const o = actx.createOscillator(), g = actx.createGain();
      o.frequency.value = kind === 'long' ? 880 : kind === 'short' ? 440 : 660;
      g.gain.setValueAtTime(0.15, actx.currentTime); g.gain.exponentialRampToValueAtTime(0.0001, actx.currentTime + 0.35);
      o.connect(g).connect(actx.destination); o.start(); o.stop(actx.currentTime + 0.36);
    } catch (e) { /* ses yok */ }
  }
  async function setWake(on) {
    try {
      if (on && 'wakeLock' in navigator) { wakeLock = await navigator.wakeLock.request('screen'); }
      else if (wakeLock) { await wakeLock.release(); wakeLock = null; }
    } catch (e) { /* desteklenmiyor */ }
  }
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible' && S.wake) setWake(true); });

  // ---------------- çizim
  const cv = $('cv'), fig = $('fig');
  const probe = document.createElement('i');
  probe.style.display = 'none';
  document.body.appendChild(probe);
  function css(v) { probe.style.color = `var(${v})`; return getComputedStyle(probe).color || '#888'; }
  function drawChart() {
    const A = st.A, k = st.k1.slice(-120);
    const W = fig.clientWidth, H = fig.clientHeight, dpr = window.devicePixelRatio || 1;
    if (!W || !H) return;
    if (cv.width !== Math.round(W * dpr) || cv.height !== Math.round(H * dpr)) { cv.width = Math.round(W * dpr); cv.height = Math.round(H * dpr); }
    const c = cv.getContext('2d');
    c.setTransform(dpr, 0, 0, dpr, 0, 0);
    c.clearRect(0, 0, W, H);
    if (k.length < 2) return;
    const ink = css('--ink'), mute = css('--mute'), line = css('--line'), lc = css('--long'), sc = css('--short'), rc = css('--range'), vc = css('--vw'), pc = css('--plan');
    const D = (st.pin && st.pin.D) || st.shown;
    let lo = Math.min(...k.map(b => b.l)), hi = Math.max(...k.map(b => b.h));
    const extra = [];
    if (D && D.plan) extra.push(D.plan.tp, D.plan.sl, D.plan.entry);
    if (D && D.action === 'range' && A && A.plans.range) extra.push(A.plans.range.long.sl, A.plans.range.short.sl);
    for (const p of extra) { lo = Math.min(lo, p); hi = Math.max(hi, p); }
    const pad = (hi - lo) * 0.06 || 0.05; lo -= pad; hi += pad;
    const right = W < 520 ? 44 : 58, top = 8, bot = 18, cw = W - right;
    const y = p => top + (hi - p) / (hi - lo) * (H - top - bot);
    const bw = cw / k.length;
    // fiyat ızgarası
    c.font = '12px Inter, system-ui, sans-serif'; c.textBaseline = 'middle';
    const step = niceStep((hi - lo) / 6);
    for (let p = Math.ceil(lo / step) * step; p <= hi; p += step) {
      c.strokeStyle = line; c.lineWidth = 1; c.beginPath(); c.moveTo(0, Math.round(y(p)) + .5); c.lineTo(cw, Math.round(y(p)) + .5); c.stroke();
      c.fillStyle = mute; c.fillText(p.toFixed(2), cw + 6, y(p));
    }
    // range kutusu
    if (A && A.range) {
      c.fillStyle = rc; c.globalAlpha = 0.1;
      c.fillRect(Math.max(0, cw - A.range.W * bw), y(A.range.hi), Math.min(cw, A.range.W * bw), y(A.range.lo) - y(A.range.hi));
      c.globalAlpha = 1;
    }
    // seviyeler
    if (A && A.ready) {
      const lv = (L, col) => { const yy = Math.round(y(L.p)) + .5; if (yy < top || yy > H - bot) return; c.strokeStyle = col; c.globalAlpha = Math.min(1, 0.3 + L.strength / 8); c.lineWidth = L.strength >= 4 ? 2 : 1; c.beginPath(); c.moveTo(0, yy); c.lineTo(cw, yy); c.stroke(); c.globalAlpha = 1; };
      A.sup.slice(0, 4).forEach(L => lv(L, lc)); A.res.slice(0, 4).forEach(L => lv(L, sc));
    }
    // mumlar
    k.forEach((b, i) => {
      const x = i * bw + bw / 2, up = b.c >= b.o;
      c.strokeStyle = c.fillStyle = up ? lc : sc;
      c.lineWidth = 1; c.beginPath(); c.moveTo(Math.round(x) + .5, y(b.h)); c.lineTo(Math.round(x) + .5, y(b.l)); c.stroke();
      const yo = y(b.o), yc = y(b.c);
      c.fillRect(x - Math.max(1, bw * 0.35), Math.min(yo, yc), Math.max(2, bw * 0.7), Math.max(1, Math.abs(yc - yo)));
    });
    // VWAP
    if (A && A.ready) { c.strokeStyle = vc; c.lineWidth = 1.5; c.setLineDash([2, 3]); c.beginPath(); c.moveTo(0, y(A.ind.vw.p)); c.lineTo(cw, y(A.ind.vw.p)); c.stroke(); c.setLineDash([]); }
    // plan çizgileri
    const planLine = (p, col, label) => {
      const yy = y(p); c.strokeStyle = col; c.lineWidth = 2; c.setLineDash([7, 5]); c.beginPath(); c.moveTo(cw * 0.55, yy); c.lineTo(cw, yy); c.stroke(); c.setLineDash([]);
      c.fillStyle = col; const tw = c.measureText(label).width + 10; c.fillRect(cw - tw - 4, yy - 10, tw, 20);
      c.fillStyle = css('--panel'); c.fillText(label, cw - tw + 1, yy);
    };
    const showPlan = P => { planLine(P.entry, pc, 'Giriş ' + f(P.entry)); planLine(P.tp, lc, 'TP ' + f(P.tp)); planLine(P.sl, sc, 'Stop ' + f(P.sl)); };
    if (D && D.plan) showPlan(D.plan);
    else if (D && D.action === 'range' && A && A.plans.range) { planLine(A.plans.range.long.entry, lc, 'Al ' + f(A.plans.range.long.entry)); planLine(A.plans.range.short.entry, sc, 'Sat ' + f(A.plans.range.short.entry)); }
    // son fiyat
    const lp = st.last || k[k.length - 1].c;
    c.fillStyle = ink; const yl = y(lp); c.fillRect(cw, yl - 10, right, 20); c.fillStyle = css('--panel'); c.fillText(f(lp), cw + 5, yl);
    // zaman etiketleri
    c.fillStyle = mute; c.textBaseline = 'alphabetic';
    for (let i = k.length - 1; i >= 0; i -= W < 520 ? 40 : 30) c.fillText(hhmm(k[i].t), Math.max(0, i * bw - 14), H - 3);
  }
  function niceStep(x) { const p = 10 ** Math.floor(Math.log10(x)), m = x / p; return (m < 1.5 ? 1 : m < 3.5 ? 2 : m < 7.5 ? 5 : 10) * p; }
  const ro = new ResizeObserver(() => drawChart());
  ro.observe(fig);

  // ---------------- arayüz
  function render() {
    renderTop();
    renderVerdict();
    renderGauges();
    renderPos();
    renderNotes();
    renderLog();
    drawChart();
  }
  function renderTop() {
    const lp = st.last || (st.k1.length ? st.k1[st.k1.length - 1].c : null);
    $('px').textContent = lp ? f(lp) : '—';
    if (lp) document.title = f(lp) + ' · SOXL Akıl Hocası';
    if (st.t24) { const e = $('chg'); e.textContent = `${st.t24.pct >= 0 ? '+' : ''}${st.t24.pct.toFixed(2)}% 24s`; e.className = 'chg ' + (st.t24.pct >= 0 ? 'up' : 'dn'); }
    const A = st.A, chips = [];
    if (A && A.session) chips.push(`<span class="chip"><b>${esc(A.session.label)}</b>${A.session.toOpen !== null ? ' · açılışa ' + A.session.toOpen + ' dk' : ''}</span>`);
    if (Number.isFinite(st.deriv.funding)) {
      const left = st.deriv.nextFundingTime ? Math.max(0, st.deriv.nextFundingTime - Date.now()) : null;
      const cd = left !== null ? ` · ${String(Math.floor(left / 3600000)).padStart(2, '0')}:${String(Math.floor(left / 60000) % 60).padStart(2, '0')}:${String(Math.floor(left / 1000) % 60).padStart(2, '0')}` : '';
      chips.push(`<span class="chip">Funding <b>${(st.deriv.funding * 100).toFixed(4)}%</b>${cd}</span>`);
    }
    if (st.deriv.mark) chips.push(`<span class="chip">Mark <b>${f(st.deriv.mark)}</b></span>`);
    if (A && A.ready) chips.push(`<span class="chip">ATR 1dk <b>${f(A.A1)}</b></span>`);
    $('chips').innerHTML = chips.join('');
    const age = st.lastMsg ? (Date.now() - st.lastMsg) / 1000 : null;
    const dot = $('dot');
    let txt, cls;
    if (DEMO) { txt = 'Demo verisi'; cls = 'mid'; }
    else if (st.wsState === 'canlı' && age !== null && age < 10) { txt = 'Canlı'; cls = 'ok'; }
    else if (st.k1.length && !st.restErr) { txt = st.wsState === 'canlı' ? `Veri ${Math.round(age || 0)} sn önce` : 'REST ile (yavaş)'; cls = 'mid'; }
    else { txt = st.restErr ? 'Bağlantı yok' : 'Bağlanıyor…'; cls = st.restErr ? 'bad' : ''; }
    dot.className = 'dot ' + cls; $('connTxt').textContent = txt;
  }
  function moneyRows(P) {
    const m = P.money, row = (a, b, cls) => `<dt>${a}</dt><dd class="${cls || ''}">${b}</dd>`;
    return '<dl>'
      + row('Emir', P.how === 'now' ? 'Hemen (limit, en iyi fiyat)' : 'Limit')
      + row('Giriş', f(P.entry), 'big')
      + row('TP', f(P.tp), 'big up')
      + row('Stop', f(P.sl), 'big dn')
      + row('Kâr (TP)', E.signUsd(m.win), 'up')
      + row('Zarar (stop)', E.signUsd(m.loss), 'dn')
      + row('R/R', '1:' + P.rrNet.toFixed(1))
      + row('Likidasyon', f(m.liq))
      + row('Kaldıraç', `${S.lev}x (güvenli ≤${P.safeLev}x)`)
      + '</dl>';
  }
  function renderVerdict() {
    const v = $('verdict'), A = st.A;
    if (!A || !A.ready) {
      v.className = 'verdict';
      if (st.restErr && !st.k1.length) { $('vtitle').textContent = 'Veri alınamadı'; $('vsub').textContent = 'Aşağıdaki uyarıya bak.'; }
      else if (A && !A.ready) { $('vtitle').textContent = 'Isınıyor…'; $('vsub').textContent = `Analiz için ${A.need} dk daha mum gerekiyor.`; }
      return;
    }
    const pinned = st.pin && st.pin.D, D = pinned || st.shown;
    v.className = 'verdict ' + (D.action === 'wait' ? '' : D.action);
    $('vtag').textContent = { long: 'LONG', short: 'SHORT', range: 'RANGE', wait: 'BEKLE' }[D.action] + (D.weak ? ' · zayıf' : '');
    $('vstamp').textContent = pinned ? `Sorduğun an ${hhmmss(st.pin.at)} · ${Math.max(0, 60 - Math.round((Date.now() - st.pin.at) / 1000))} sn sabit` : 'Canlı · her saniye güncellenir';
    $('vtitle').textContent = D.headline;
    $('vsub').textContent = D.sub;
    $('conf').hidden = false; $('confBar').style.width = D.conf + '%'; $('confTxt').textContent = D.conf + '/100';
    let ord = '';
    if (D.plan) ord = `<div class="ords"><div class="ord"><h4>${D.plan.side === 'long' ? 'Long planı' : 'Short planı'}</h4>${moneyRows(D.plan)}</div></div>`;
    else if (D.action === 'range' && A.plans.range) ord = `<div class="ords"><div class="ord"><h4>Dipte long</h4>${moneyRows(A.plans.range.long)}</div><div class="ord"><h4>Tepede short</h4>${moneyRows(A.plans.range.short)}</div></div>`;
    $('orders').innerHTML = ord;
    $('why').innerHTML = D.why.map(x => `<li>${esc(x)}</li>`).join('');
    $('warn').innerHTML = D.warn.map(x => `<li>${esc(x)}</li>`).join('');
    $('trig').innerHTML = D.triggers.map(x => `<li>${esc(x)}</li>`).join('');
  }
  function gauge(label, val, txt, unsigned) {
    let w, l, cls;
    if (unsigned) { w = Math.max(0, Math.min(1, val)) * 100; l = 0; cls = ''; }
    else { const v = Math.max(-1, Math.min(1, val)); w = Math.abs(v) * 50; l = v >= 0 ? 50 : 50 - w; cls = v >= 0 ? 'p' : 'n'; }
    return `<div class="g"><span>${label}</span><b>${esc(txt)}</b><div class="m${unsigned ? ' u' : ''}"><i class="${cls}" style="left:${l}%;width:${w}%"></i></div></div>`;
  }
  function renderGauges() {
    const A = st.A;
    if (!A || !A.ready) { $('gauges').innerHTML = ''; return; }
    const I = A.ind, sgn = (x, a, b) => (x > 0.25 ? a : x < -0.25 ? b : 'nötr');
    const reg = { up: 'Trend yukarı', down: 'Trend aşağı', range: 'Range', chop: 'Kararsız' }[A.regime] + (A.squeeze ? ' · sıkışma' : '') + (A.shock ? ' · sert' : '');
    $('gauges').innerHTML = [
      gauge('Rejim', A.regime === 'up' ? 0.8 : A.regime === 'down' ? -0.8 : 0, reg),
      gauge('Trend', I.T, sgn(I.T, 'yukarı', 'aşağı') + ' ' + (I.T * 100).toFixed(0)),
      gauge('Akış (taker)', I.F, sgn(I.F, 'alıcı', 'satıcı') + ' ' + (I.F * 100).toFixed(0)),
      gauge('Emir defteri', I.I, A.book ? sgn(I.I, 'alış ağır', 'satış ağır') + ' ' + (I.I * 100).toFixed(0) : 'veri yok'),
      gauge('RSI 1dk', (I.r1 - 50) / 50, I.r1.toFixed(0)),
      gauge('VWAP sapma', I.z / 3, (I.z >= 0 ? '+' : '') + I.z.toFixed(1) + 'σ'),
      gauge('Long puanı', A.scores.long / 100, A.scores.long + '/100', true),
      gauge('Short puanı', A.scores.short / 100, A.scores.short + '/100', true),
    ].join('');
  }
  function renderPos() {
    const A = st.A, box = $('advice');
    if (!st.pos) { box.innerHTML = '<p class="empty">Pozisyon açtıysan gir: tut / kâr al / kapat diye söylerim.</p>'; return; }
    if (!A || !A.ready) { box.innerHTML = ''; return; }
    const r = E.advise(A, st.pos);
    box.innerHTML = `<h4 class="${r.pnl >= 0 ? 'up' : 'dn'}">${esc(r.head)}</h4>` + r.lines.map(x => `<p>${esc(x)}</p>`).join('');
  }
  function renderNotes() {
    const A = st.A;
    $('notes').innerHTML = A && A.ready ? A.notes.map(x => `<li>${esc(x)}</li>`).join('') : '';
    const d = st.deriv, chips = [];
    if (d.mark && d.index) chips.push(`Endeks <b>${f(d.index)}</b>`);
    if (d.oiHist && d.oiHist.length > 12) { const a = d.oiHist[d.oiHist.length - 13].oi, b = d.oiHist[d.oiHist.length - 1].oi; chips.push(`OI 1s <b>${((b - a) / a * 100).toFixed(1)}%</b>`); }
    if (Number.isFinite(d.lsr)) chips.push(`Long/Short hesap <b>${d.lsr.toFixed(2)}</b>`);
    if (Number.isFinite(d.topLsr)) chips.push(`Büyük oyuncu L/S <b>${d.topLsr.toFixed(2)}</b>`);
    if (Number.isFinite(d.taker)) chips.push(`Taker al/sat 5dk <b>${d.taker.toFixed(2)}</b>`);
    if (st.t24) chips.push(`24s <b>${f(st.t24.low)}–${f(st.t24.high)}</b>`);
    $('deriv').innerHTML = chips.map(x => `<span class="chip">${x}</span>`).join('');
  }
  function renderLog() {
    const res = { tp: 'TP ✓', sl: 'Stop ✗', time: 'Süre doldu', 'dolmadı': 'Dolmadı', bekliyor: 'Bekliyor…' };
    $('logBody').innerHTML = st.log.slice(0, 40).map(L => `<tr><td>${hhmm(L.t)}</td><td>${esc(L.head)}</td><td>${res[L.status] || esc(L.status)}${L.mins != null && L.status !== 'dolmadı' ? ` (${L.mins} dk)` : ''}</td><td class="n ${L.pnl > 0 ? 'up' : L.pnl < 0 ? 'dn' : ''}">${L.pnl != null ? E.signUsd(L.pnl) : ''}</td></tr>`).join('')
      || '<tr><td colspan="4" class="empty">Henüz sinyal yok. Hoca LONG/SHORT/RANGE dediğinde buraya yazılır ve sonucu takip edilir.</td></tr>';
    const done = st.log.filter(L => L.pnl != null);
    const w = done.filter(L => L.pnl > 0).length, net = done.reduce((s, L) => s + L.pnl, 0);
    $('logSum').textContent = done.length ? `Canlı karne: ${done.length} işlem, %${Math.round(w / done.length * 100)} kazanç, net ${E.signUsd(net)} (kaydedildiği andaki ayarlarla).` : '';
  }
  function renderBt() {
    const b = st.bt;
    if (!b) return;
    $('bt').textContent = b.n
      ? `Son ${Math.round(b.hours)} saatin 1 dk mumlarında bu kurallar: ${b.n} işlem, %${Math.round(b.winRate * 100)} kazanç (TP ${b.tp} / stop ${b.sl} / süre ${b.time}), net ${E.signUsd(b.net)}, en kötü düşüş ${E.signUsd(b.maxDD)} (${S.lev}x · $${S.margin}). Geçmişte emir defteri verisi yok; canlıda sonuç farklı olabilir.`
      : `Son ${Math.round(b.hours)} saatte kurallar işlem açmazdı.`;
  }
  function showBanner(html, demo) {
    const b = $('banner'); b.hidden = !html; b.innerHTML = html || ''; b.className = 'banner' + (demo ? ' demo' : '');
  }

  // ---------------- olaylar
  $('ask').addEventListener('click', async () => {
    const btn = $('ask'); btn.disabled = true; btn.textContent = 'Bakıyorum…';
    if (S.sound) beep('x');
    if (!DEMO) await Promise.allSettled([loadDepth(), loadPremium(), loadKlines(3)]);
    evaluate(true);
    if (st.A && st.A.ready) {
      st.pin = { at: Date.now(), D: st.A.decision };
      if (st.A.decision.action !== 'wait') logSignal(st.A.decision, st.A);
      render();
    }
    btn.disabled = false; btn.textContent = 'Şimdi ne yapayım?';
    $('verdict').scrollIntoView({ behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth', block: 'start' });
  });
  const pf = $('posForm');
  function fillPosForm() {
    const p = st.pos || {};
    $('pEntry').value = p.entry || '';
    $('pLev').value = p.lev || S.lev;
    $('pMargin').value = p.margin || S.margin;
    pf.querySelector(`input[name=side][value=${p.side === 'short' ? 'short' : 'long'}]`).checked = true;
  }
  pf.addEventListener('submit', e => {
    e.preventDefault();
    const entry = parseFloat($('pEntry').value.replace(',', '.'));
    if (!(entry > 0)) return;
    st.pos = { side: pf.querySelector('input[name=side]:checked').value, entry, lev: +$('pLev').value || S.lev, margin: +$('pMargin').value || S.margin };
    store.set('pos', st.pos); renderPos();
  });
  $('posClear').addEventListener('click', () => { st.pos = null; store.set('pos', null); fillPosForm(); renderPos(); });
  $('logClear').addEventListener('click', () => { st.log = []; store.set('log2', []); renderLog(); });

  const sf = $('setForm');
  const PCT = ['makerFee', 'takerFee', 'mmr'];
  function fillSettings() {
    for (const el of sf.elements) {
      if (!el.name) continue;
      if (el.type === 'checkbox') el.checked = !!S[el.name];
      else el.value = PCT.includes(el.name) ? +(S[el.name] * 100).toFixed(4) : S[el.name];
    }
  }
  sf.addEventListener('change', e => {
    const el = e.target;
    if (el.type === 'checkbox') {
      S[el.name] = el.checked;
      if (el.name === 'wake') setWake(el.checked);
      if (el.name === 'sound' && el.checked) beep('x');
      store.set('prefs', { sound: S.sound, wake: S.wake });
      return;
    }
    const v = parseFloat(String(el.value).replace(',', '.'));
    if (!Number.isFinite(v) || v < 0) { fillSettings(); return; }
    S[el.name] = PCT.includes(el.name) ? v / 100 : v;
    const { sound, wake, ...keep } = S; store.set('settings', keep);
    st.shown = null; evaluate(true); runBacktest();
  });
  sf.addEventListener('submit', e => e.preventDefault());

  // ---------------- başlat
  async function start() {
    fillSettings(); fillPosForm(); render();
    if (DEMO) {
      startDemo();
      showBanner('<b>Demo modu:</b> sentetik veri. Gerçek veri için adresin sonundaki <code>?demo</code> kısmını sil.', true);
    } else {
      const [k] = await Promise.allSettled([loadKlines(1500), loadDepth(), loadPremium(), load24()]);
      if (k.status === 'rejected') {
        st.restErr = k.reason && k.reason.message || 'bilinmeyen hata';
        const cors = /Failed to fetch|NetworkError|Load failed/i.test(st.restErr);
        showBanner(`<b>Binance verisi alınamadı</b> (${esc(st.restErr)}). `
          + (VIA_APP ? 'Tablet internete bağlı mı? Uygulama Binance\'e ulaşamıyor. '
            : cors ? 'Tarayıcı Binance\'e doğrudan erişemiyor (CORS). Sayfayı tabletteki <b>SOXLB Takip</b> uygulaması üzerinden aç: tablette <code>http://127.0.0.1:8000/hoca/</code>, telefonda <code>http://&lt;tablet-tailscale-adı&gt;:8000/hoca/</code>. ' : '')
          + 'VPN açıksa (özellikle ABD konumlu) kapat; Binance bazı ülkelerden erişimi engeller. Canlı akış bağlanırsa mumlar birikince (60 dk) analiz kendiliğinden başlar. Denemek için <a href="?demo">demo modu</a>.');
      }
      connectWS();
      loadDeriv();
      setInterval(() => loadDepth().catch(() => {}), 10000);
      setInterval(() => { loadPremium().catch(() => {}); load24().catch(() => {}); }, 30000);
      setInterval(() => loadDeriv(), 60000);
      setInterval(() => {
        // WebSocket sessizse REST'ten mum tamamla
        if (Date.now() - st.lastMsg > 5000) loadKlines(st.k1.length ? 3 : 1500).then(() => { if (st.restErr) { st.restErr = null; showBanner(''); } if (st.wsState !== 'canlı') st.last = st.k1[st.k1.length - 1].c; }).catch(() => {});
      }, 3000);
      setInterval(() => loadKlines(5).catch(() => {}), 60000);
    }
    evaluate(true);
    setInterval(() => evaluate(false), 1000);
    setTimeout(runBacktest, 600);
    setInterval(runBacktest, 15 * 60000);
    if (S.wake) setWake(true);
  }
  start();
}
