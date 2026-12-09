'use strict';
/* SOXLB Takip dashboard — tek sayfa, ECharts. Tüm metinler textContent ile eklenir. */

const C = {
  s1: '#338ced', s2: '#e76624', s3: '#00a888', s4: '#d28e05', s7: '#9887ef', s5: '#e24d8b',
  sell: '#eb6263', text: '#efefef', text2: '#9c9c9c', grid: '#2a2a2a', axis: '#3a3a3a', surface: '#191919'
};
// Isı haritası: koyu zeminde düşük miktar zemine yakın, büyük miktar parlak.
const BLUE = ['#10223a', '#0e3d7e', '#0f4a96', '#1757ac', '#1b64be', '#2370cd', '#257de0', '#338ced', '#519ced', '#6aabf1', '#84b9f3', '#9dc8f7', '#b6d5f8', '#cce3fd'];
const RED = ['#2e1516', '#5a1d1e', '#7a2627', '#9b3233', '#b23a3b', '#c74445', '#d65051', '#e05a5b', '#eb6263', '#f07b7b', '#f28b8b', '#f5a3a3', '#f8b4b4', '#fcd9d9'];

// Karşılaştırma çizgileri: paletin kalan kategorik renkleri (mavi odak, turuncu BTC, kırmızı satış için ayrıldı)
const OVER_COLORS = ['#00a888', '#d28e05', '#e24d8b', '#9887ef', '#0aac23', '#c4c4c4'];

const S = {
  live: true, from: 0, to: 0, dur: 1800, pmode: 'pct', list: 'walls',
  series: null, klines: null, walls: [], trades: [], gaps: [], logs: [],
  status: null, ws: null, charts: {}, symbol: 'SOXLB', btcSymbol: 'BTC', lastHeat: 0, lastAnalysis: 0, loading: false,
  // sym: odaktaki sembol (defter grafikleri, analiz, listeler bunun için); main: ana sembol
  sym: '', main: '', syms: [], over: {}, overSel: [], cmpLast: 0, cmpGen: 0
};
const short = (s) => String(s || '').replace(/(USDT|USDC)$/, '');
const symQ = () => `sym=${encodeURIComponent(S.sym)}&from=${S.from}&to=${S.to}`;
const others = () => S.syms.filter((x) => x !== S.sym);
const overColor = (sym) => OVER_COLORS[Math.max(0, others().indexOf(sym)) % OVER_COLORS.length];

const $ = (id) => document.getElementById(id);
const nf = (d) => new Intl.NumberFormat('tr-TR', { maximumFractionDigits: d, minimumFractionDigits: d });
const fmt = (v, d = 2) => (v == null || Number.isNaN(v)) ? '—' : nf(d).format(v);
const pad = (n) => String(n).padStart(2, '0');
const tHMS = (ms) => { const d = new Date(ms); return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`; };
const tDMHM = (ms) => { const d = new Date(ms); return `${pad(d.getDate())}.${pad(d.getMonth() + 1)} ${pad(d.getHours())}:${pad(d.getMinutes())}`; };
const tHM = (ms) => { const d = new Date(ms); return `${pad(d.getHours())}:${pad(d.getMinutes())}`; };
// Eksen etiketi: kısa aralıkta saniyeli, uzunda gün.ay saat
const tAxis = (ms) => { const sp = S.to - S.from; return sp > 2 * 86400 ? tDMHM(ms) : (sp > 900 ? tHM(ms) : tHMS(ms)); };
const tLabel = (ms) => (S.to - S.from > 2 * 86400 ? tDMHM(ms) : tHMS(ms));
function esc(s) { return String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c])); }
function el(tag, text, cls) { const e = document.createElement(tag); if (text != null) e.textContent = text; if (cls) e.className = cls; return e; }

// ------------------------------------------------------------------ API
const sleep = ms => new Promise(res => setTimeout(res, ms));
// Tailscale bağlantısı anlık koparsa isteği birkaç kez yeniden dener
async function api(path, opts) {
  let lastErr;
  for (let i = 0; i < 4; i++) {
    try {
      const r = await fetch(path, Object.assign({ credentials: 'same-origin', cache: 'no-store' }, opts || {}));
      if (r.status === 401) { showLogin(); throw new Error('auth'); }
      if (r.status >= 500 && i < 3) { lastErr = new Error('HTTP ' + r.status); await sleep(1500 * (i + 1)); continue; }
      return await r.json();
    } catch (e) {
      if (e.message === 'auth') throw e;
      lastErr = e;
      if (i < 3) await sleep(1500 * (i + 1));
    }
  }
  throw lastErr;
}
function showLogin() { $('login').classList.remove('hidden'); $('pw').focus(); }

$('loginForm').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  $('loginErr').textContent = '';
  const body = new URLSearchParams({ password: $('pw').value });
  try {
    const r = await fetch('/api/login', { method: 'POST', body, credentials: 'same-origin' });
    const j = await r.json();
    if (j.ok) { $('login').classList.add('hidden'); $('pw').value = ''; start(); }
    else $('loginErr').textContent = j.error || 'Giriş başarısız';
  } catch (e) { $('loginErr').textContent = 'Sunucuya ulaşılamadı'; }
});
$('logoutBtn').addEventListener('click', async () => { await fetch('/api/logout', { method: 'POST' }); location.reload(); });

// ------------------------------------------------------------------ durum çubuğu
function chip(text, dot) {
  const c = el('span', null, 'chip');
  if (dot) c.appendChild(el('span', null, 'dot ' + dot));
  c.appendChild(document.createTextNode(text));
  return c;
}
function renderStatus(st) {
  if (!st) return;
  S.status = st;
  const bar = $('statusbar');
  bar.replaceChildren();
  const age = st.lastDataAgeSec;
  const healthy = st.connected && st.bookSynced && age >= 0 && age < 10;
  const connTxt = !st.connected ? 'Bağlantı yok' : (st.bookSynced ? 'Bağlı · defter senkron' : 'Bağlı · defter senkronlanıyor');
  bar.appendChild(chip(connTxt, healthy ? 'good' : (st.connected ? 'warn' : 'bad')));
  bar.appendChild(chip('Son veri: ' + (age < 0 ? '—' : age + ' sn önce')));
  bar.appendChild(chip('Kayıt (bugün): ' + fmt(st.recordsToday, 0)));
  bar.appendChild(chip('Senkron hatası: ' + st.resyncsToday, st.resyncsToday > 0 ? 'warn' : null));
  bar.appendChild(chip('Boşluk (bugün): ' + st.gapsToday, st.gapsToday > 0 ? 'warn' : null));
  if (st.disk) bar.appendChild(chip(`Disk: %${fmt(st.disk.usedPct, 0)} dolu · ${fmt(st.disk.freeGb, 0)} GB boş`, st.disk.usedPct >= 85 ? 'bad' : null));
  if (st.battery) bar.appendChild(chip(`Pil: %${st.battery.level}${st.battery.charging ? ' · şarjda' : ' · şarjda değil'}`,
    st.battery.charging ? null : (st.battery.level < 30 ? 'bad' : 'warn')));
  if (st.backfill) bar.appendChild(chip('Boşluk dolduruluyor…', 'warn'));
  if (st.webError) bar.appendChild(chip(st.webError, 'bad'));
  S.symbol = st.symbol || S.symbol;
  $('title').textContent = S.symbol + ' Takip';
  const lp = $('lastPrice'); lp.replaceChildren();
  if (st.price != null) { lp.appendChild(el('b', fmt(st.price, 4))); lp.appendChild(document.createTextNode(' ' + S.symbol + '  ·  ')); }
  if (st.btc != null) { lp.appendChild(el('b', fmt(st.btc, 2))); lp.appendChild(document.createTextNode(' ' + short(st.btcSymbol || S.btcSymbol))); }
  // Tüm semboller: nokta = kayıt durumu; dokununca o sembole odaklanılır
  const mb = $('marketbar'); mb.replaceChildren();
  if (st.markets && st.markets.length > 1) {
    for (const m of st.markets) {
      const a = m.lastDataAgeSec;
      const ok = m.connected && m.bookSynced && a >= 0 && a < 10;
      const b = el('button', null, 'chip' + (m.symbol === S.sym ? ' focus' : ''));
      b.type = 'button';
      b.appendChild(el('span', null, 'dot ' + (ok ? 'good' : (m.connected ? 'warn' : 'bad'))));
      b.appendChild(document.createTextNode(`${m.short} ${m.price == null ? '—' : fmt(m.price, m.price < 100 ? 3 : 2)}`));
      b.title = (ok ? 'Kayıt sorunsuz' : (m.connected ? 'Emir defteri senkronlanıyor' : 'Bağlantı yok')) + ` · senkron hatası ${m.resyncsToday} · boşluk ${m.gapsToday}`;
      b.setAttribute('aria-label', `${m.short}: ${b.title}. Odaklanmak için dokunun.`);
      b.addEventListener('click', () => setFocus(m.symbol));
      mb.appendChild(b);
    }
  }
}

// ------------------------------------------------------------------ semboller
async function initSymbols() {
  try {
    const j = await api('/api/symbols');
    S.main = j.main; S.syms = (j.symbols && j.symbols.length) ? j.symbols : [j.main];
    S.btcSymbol = short(j.btc);
  } catch (e) {
    S.main = S.main || 'SOXLBUSDT'; S.syms = [S.main];
  }
  const saved = localStorage.getItem('sym');
  S.sym = S.syms.includes(saved) ? saved : S.main;
  let sel = null;
  try { sel = JSON.parse(localStorage.getItem('over') || 'null'); } catch (e) { /* */ }
  if (!Array.isArray(sel)) sel = ['QQQBUSDT', 'NVDABUSDT', S.main];
  S.overSel = sel.filter((x) => S.syms.includes(x));
  const box = $('sym'); box.replaceChildren();
  for (const x of S.syms) { const o = el('option', short(x)); o.value = x; box.appendChild(o); }
  box.value = S.sym;
  box.parentElement.classList.toggle('hidden', S.syms.length < 2);
  applySymLabels();
}
function applySymLabels() {
  document.querySelectorAll('.symShort').forEach((x) => { x.textContent = short(S.sym); });
  $('symA').textContent = short(S.sym); $('symB').textContent = S.btcSymbol;
  renderOverChips();
}
function renderOverChips() {
  const box = $('overChips'); box.replaceChildren();
  for (const x of others()) {
    const on = S.overSel.includes(x);
    const b = el('button', null, on ? 'on' : ''); b.type = 'button';
    const sw = el('span', null, 'sw'); sw.style.background = overColor(x);
    b.appendChild(sw); b.appendChild(document.createTextNode(short(x)));
    b.setAttribute('aria-pressed', String(on));
    b.addEventListener('click', () => toggleOver(x));
    box.appendChild(b);
  }
  box.parentElement.classList.toggle('hidden', others().length === 0);
}
async function toggleOver(x) {
  const i = S.overSel.indexOf(x);
  if (i >= 0) S.overSel.splice(i, 1); else S.overSel.push(x);
  localStorage.setItem('over', JSON.stringify(S.overSel));
  renderOverChips();
  if (i < 0) await loadOverlay(x);
  drawPrice(false);
}
function setFocus(x) {
  if (!S.syms.includes(x) || x === S.sym) return;
  S.sym = x; localStorage.setItem('sym', x); $('sym').value = x;
  applySymLabels();
  if (S.status) renderStatus(S.status);
  load();
}
async function loadOverlay(x) {
  try {
    if (S.to - S.from > 3 * 86400) {
      const k = await api(`/api/klines?sym=${encodeURIComponent(x)}&from=${S.from}&to=${S.to}`);
      S.over[x] = { res: 60, t: k.k.map((r) => r[0] / 1000), p: k.k.map((r) => r[4]) };
    } else {
      const r = await api(`/api/series?sym=${encodeURIComponent(x)}&from=${S.from}&to=${S.to}&cols=p`);
      S.over[x] = { res: r.res, t: r.t, p: r.p };
    }
  } catch (e) { delete S.over[x]; }
}

// ------------------------------------------------------------------ aralık seçimi
function initControls() {
  const now = new Date();
  $('day').value = `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
  const st = new Date(Date.now() - S.dur * 1000);
  $('start').value = `${pad(st.getHours())}:${pad(st.getMinutes())}`;
  $('dur').addEventListener('change', () => { S.dur = +$('dur').value; if (S.live) load(); });
  $('sym').addEventListener('change', () => setFocus($('sym').value));
  $('cmpBtn').addEventListener('click', () => loadCompare(true));
  $('liveBtn').addEventListener('click', () => setLive(!S.live));
  $('loadBtn').addEventListener('click', () => { setLive(false, true); load(); });
  $('day').addEventListener('change', () => setLive(false, true));
  $('start').addEventListener('change', () => setLive(false, true));
  document.querySelectorAll('[data-pmode]').forEach((b) => b.addEventListener('click', () => {
    S.pmode = b.dataset.pmode;
    document.querySelectorAll('[data-pmode]').forEach((x) => x.classList.toggle('on', x === b));
    drawPrice(true);
  }));
  document.querySelectorAll('[data-list]').forEach((b) => b.addEventListener('click', () => {
    S.list = b.dataset.list;
    document.querySelectorAll('[data-list]').forEach((x) => x.classList.toggle('on', x === b));
    loadList();
  }));
  $('anBtn').addEventListener('click', () => loadAnalysis(true));
  $('csvBtn').addEventListener('click', () => {
    computeRange();
    location.href = `/api/csv?type=${encodeURIComponent($('csvType').value)}&${symQ()}`;
  });
}

function setLive(on, silent) {
  S.live = on;
  const b = $('liveBtn');
  b.classList.toggle('on', on);
  b.setAttribute('aria-pressed', String(on));
  b.textContent = on ? '● Canlı' : '○ Canlı';
  if (on && !silent) load();
}

function computeRange() {
  S.dur = +$('dur').value;
  if (S.live) {
    S.to = Math.floor(Date.now() / 1000);
    S.from = S.to - S.dur + 1;
  } else {
    const [y, m, d] = $('day').value.split('-').map(Number);
    const [hh, mm] = ($('start').value || '00:00').split(':').map(Number);
    S.from = Math.floor(new Date(y, m - 1, d, hh, mm, 0).getTime() / 1000);
    S.to = S.from + S.dur - 1;
  }
  $('rangeInfo').textContent = `${S.live ? 'Canlı · ' : ''}${tDMHM(S.from * 1000)} → ${tDMHM(S.to * 1000)}`;
}

// ------------------------------------------------------------------ grafik ortak
function baseOpt() {
  return {
    animation: false,
    backgroundColor: 'transparent',
    textStyle: { color: C.text2, fontSize: 11 },
    tooltip: {
      trigger: 'axis', confine: true, backgroundColor: '#222', borderColor: '#2e2e2e',
      textStyle: { color: C.text, fontSize: 12 }, axisPointer: { type: 'line', lineStyle: { color: '#777', width: 1 } }
    },
    dataZoom: [{ type: 'inside', filterMode: 'none', xAxisIndex: 'all' }]
  };
}
function timeAxis(gridIndex, show = true) {
  return {
    type: 'time', gridIndex, min: S.from * 1000, max: S.to * 1000, show,
    axisLine: { lineStyle: { color: C.axis } }, splitLine: { show: false },
    axisLabel: { color: C.text2, hideOverlap: true, formatter: (v) => tAxis(v) }
  };
}
function valAxis(extra) {
  return Object.assign({
    type: 'value', scale: true, axisLine: { show: false },
    splitLine: { lineStyle: { color: C.grid } }, axisLabel: { color: C.text2 }
  }, extra || {});
}
function lineSeries(name, data, color, extra) {
  return Object.assign({
    name, type: 'line', data, showSymbol: false, symbol: 'none', sampling: 'lttb', connectNulls: false,
    lineStyle: { width: 2, color }, itemStyle: { color }, emphasis: { disabled: true }
  }, extra || {});
}
function tipRows(params, digits) {
  if (!params.length) return '';
  let h = `<div style="color:${C.text2}">${esc(tLabel(params[0].value[0]))}</div>`;
  for (const p of params) {
    const v = p.value[1];
    if (v == null) continue;
    const d = typeof digits === 'function' ? digits(p) : digits;
    h += `<div><span style="display:inline-block;width:12px;height:2px;background:${p.color};vertical-align:middle;margin-right:6px"></span><b>${esc(fmt(v, d))}</b> <span style="color:${C.text2}">${esc(p.seriesName)}</span></div>`;
  }
  return h;
}
function chart(id) {
  if (!S.charts[id]) {
    S.charts[id] = echarts.init($(id), null, { renderer: 'canvas' });
  }
  return S.charts[id];
}
window.addEventListener('resize', () => Object.values(S.charts).forEach((c) => c.resize()));

// ------------------------------------------------------------------ seri verisi
function col(name) { return S.series ? S.series[name] : []; }
function gapPairs(t, v, res, f) {
  // Veri olmayan aralıklarda çizgi kesilir (eksik noktalar düz çizgiyle birleştirilmez).
  const out = [];
  const gap = Math.max(5, res * 3);
  for (let i = 0; i < t.length; i++) {
    if (i > 0 && t[i] - t[i - 1] > gap) out.push([(t[i - 1] + res) * 1000, null]);
    out.push([t[i] * 1000, f ? f(v[i], i) : v[i]]);
  }
  return out;
}
function pairs(name, f) { return gapPairs(col('t'), col(name), S.series ? S.series.res : 1, f); }
const toPct = (arr) => { const b = firstVal(arr.map((x) => x[1])); return arr.map(([t, v]) => [t, v == null || !b ? null : (v / b - 1) * 100]); };
function firstVal(a) { for (const x of a) if (x != null) return x; return null; }

function drawPrice(reset) {
  const c = chart('chPrice');
  let pA, pB;
  const useK = S.klines && S.to - S.from > 3 * 86400;
  if (useK) {
    pA = S.klines.a.map((k) => [k[0], k[4]]);
    pB = S.klines.b.map((k) => [k[0], k[4]]);
  } else {
    pA = pairs('p'); pB = pairs('btc');
  }
  const opt = baseOpt();
  const nameA = short(S.sym);
  $('priceHint').textContent = S.pmode === 'pct'
    ? '% değişim görünümünde hepsi aynı ölçekte: hangisinin önce hareket ettiği doğrudan görülür.'
    : `Fiyat görünümünde yalnızca ${nameA} ve ${S.btcSymbol} gösterilir; karşılaştırma için % değişime geçin.`;
  if (S.pmode === 'pct') {
    const pa = toPct(pA), pb = toPct(pB);
    const overs = others().filter((x) => S.overSel.includes(x) && S.over[x]).map((x) => {
      const o = S.over[x], color = overColor(x);
      return lineSeries(short(x), toPct(gapPairs(o.t, o.p, o.res)), color, { lineStyle: { width: 1.5, color } });
    });
    Object.assign(opt, {
      grid: { left: 8, right: 12, top: 28, bottom: 24, containLabel: true },
      legend: { top: 0, left: 0, textStyle: { color: C.text2 }, icon: 'roundRect', itemHeight: 3, itemWidth: 14 },
      xAxis: timeAxis(0),
      yAxis: valAxis({ axisLabel: { color: C.text2, formatter: (v) => '%' + fmt(v, 2) } }),
      tooltip: Object.assign(baseOpt().tooltip, { formatter: (ps) => tipRows(ps, 3).replace(/<b>/g, '<b>%') }),
      series: [lineSeries(nameA, pa, C.s1, { z: 3, lineStyle: { width: 2.5, color: C.s1 } }), lineSeries(S.btcSymbol, pb, C.s2), ...overs]
    });
  } else {
    Object.assign(opt, {
      grid: { left: 8, right: 8, top: 28, bottom: 24, containLabel: true },
      legend: { top: 0, left: 0, textStyle: { color: C.text2 }, icon: 'roundRect', itemHeight: 3, itemWidth: 14 },
      xAxis: timeAxis(0),
      yAxis: [valAxis({ name: nameA, nameTextStyle: { color: C.s1 }, axisLabel: { color: C.text2 } }),
        valAxis({ name: S.btcSymbol, nameTextStyle: { color: C.s2 }, splitLine: { show: false }, axisLabel: { color: C.text2 } })],
      tooltip: Object.assign(baseOpt().tooltip, { formatter: (ps) => tipRows(ps, (p) => (p.seriesIndex === 0 ? 4 : 2)) }),
      series: [lineSeries(nameA, pA, C.s1), lineSeries(S.btcSymbol, pB, C.s2, { yAxisIndex: 1 })]
    });
  }
  c.setOption(opt, { notMerge: true });
  if (reset) c.dispatchAction({ type: 'dataZoom', start: 0, end: 100 });
}

function drawImb() {
  const c = chart('chImb');
  const p = col('p'); const p0 = firstVal(p);
  const pct = pairs('p', (v) => (v == null || !p0 ? null : (v / p0 - 1) * 100));
  const opt = baseOpt();
  Object.assign(opt, {
    axisPointer: { link: [{ xAxisIndex: 'all' }] },
    legend: { top: 0, left: 0, textStyle: { color: C.text2 }, icon: 'roundRect', itemHeight: 3, itemWidth: 14,
      selected: { 'Tüm kitap': false } },
    grid: [{ left: 8, right: 12, top: 64, height: '26%', containLabel: true }, { left: 8, right: 12, top: '52%', bottom: 24, containLabel: true }],
    xAxis: [Object.assign(timeAxis(0), { axisLabel: { show: false } }), timeAxis(1)],
    yAxis: [valAxis({ gridIndex: 0, axisLabel: { color: C.text2, formatter: (v) => '%' + fmt(v, 2) } }),
      valAxis({ gridIndex: 1, min: -1, max: 1, scale: false, axisLabel: { color: C.text2, formatter: (v) => fmt(v, 1) } })],
    tooltip: Object.assign(baseOpt().tooltip, { formatter: (ps) => tipRows(ps, (x) => (x.seriesIndex === 0 ? 3 : 3)) }),
    series: [
      lineSeries(short(S.sym) + ' % değişim', pct, C.s1, { xAxisIndex: 0, yAxisIndex: 0 }),
      lineSeries('±%0.5', pairs('i05'), C.s3, { xAxisIndex: 1, yAxisIndex: 1, lineStyle: { width: 1.5, color: C.s3 } }),
      lineSeries('±%1', pairs('i1'), C.s4, { xAxisIndex: 1, yAxisIndex: 1, lineStyle: { width: 1.5, color: C.s4 } }),
      lineSeries('±%2', pairs('i2'), C.s7, { xAxisIndex: 1, yAxisIndex: 1, lineStyle: { width: 1.5, color: C.s7 } }),
      lineSeries('Tüm kitap', pairs('imb'), C.s5, { xAxisIndex: 1, yAxisIndex: 1, lineStyle: { width: 1.5, color: C.s5 } })
    ]
  });
  c.setOption(opt, { notMerge: true });
}

function drawVol() {
  const c = chart('chVol');
  const res = S.series ? S.series.res : 1;
  const opt = baseOpt();
  Object.assign(opt, {
    grid: { left: 8, right: 12, top: 28, bottom: 24, containLabel: true },
    legend: { top: 0, left: 0, textStyle: { color: C.text2 }, itemHeight: 10, itemWidth: 10 },
    xAxis: timeAxis(0),
    yAxis: valAxis({ scale: false, axisLabel: { color: C.text2, formatter: (v) => fmt(Math.abs(v), 0) } }),
    tooltip: Object.assign(baseOpt().tooltip, { axisPointer: { type: 'line', lineStyle: { color: '#777' } },
      formatter: (ps) => tipRows(ps.map((p) => Object.assign({}, p, { value: [p.value[0], p.value[1] == null ? null : Math.abs(p.value[1])] })), 3) }),
    series: [
      { name: `Alış (${res} sn)`, type: 'bar', stack: 'v', large: true, data: pairs('buy', (v) => v || null),
        itemStyle: { color: C.s1, borderRadius: [2, 2, 0, 0] }, barMaxWidth: 8 },
      { name: `Satış (${res} sn)`, type: 'bar', stack: 'v', large: true, data: pairs('sell', (v) => (v ? -v : null)),
        itemStyle: { color: C.sell, borderRadius: [0, 0, 2, 2] }, barMaxWidth: 8 }
    ]
  });
  c.setOption(opt, { notMerge: true });
}

// ------------------------------------------------------------------ ısı haritası
function heatLegend() {
  const lg = $('hmLegend'); lg.replaceChildren();
  const mk = (ramp, txt) => {
    const s = el('span'); const r = el('span', null, 'ramp');
    r.style.background = `linear-gradient(90deg, ${ramp[1]}, ${ramp[7]}, ${ramp[13]})`;
    s.appendChild(r); s.appendChild(document.createTextNode(txt)); lg.appendChild(s);
  };
  mk(BLUE, 'Alış emirleri (az → çok)'); mk(RED, 'Satış emirleri (az → çok)');
  const items = [['#efefef', 'Duvar belirdi'], [C.s4, 'Duvar yendi'], [C.s7, 'Duvar çekildi']];
  for (const [col, t] of items) { const s = el('span'); const w = el('span', null, 'sw'); w.style.background = col; w.style.transform = 'rotate(45deg) scale(.8)'; s.appendChild(w); s.appendChild(document.createTextNode(t)); lg.appendChild(s); }
}

async function loadHeat() {
  const c = chart('chHeat');
  S.lastHeat = Date.now();
  let h;
  try { h = await api(`/api/heatmap?${symQ()}`); } catch (e) { return; }
  if (h.error) { $('hmMsg').textContent = h.error; c.clear(); return; }
  $('hmMsg').textContent = `${h.snapshots} snapshot · fiyat adımı ${fmt(h.pStep, 4)} · ${h.cols} zaman dilimi`;
  const data = [];
  const max = h.max || 1;
  const t0 = h.from * 1000, step = h.tStep * 1000;
  for (let i = 0; i < h.cells.length; i += 4) {
    const ci = h.cells[i], ri = h.cells[i + 1], v = h.cells[i + 2], side = h.cells[i + 3];
    const ramp = side > 0 ? BLUE : RED;
    const k = Math.min(ramp.length - 1, Math.floor(Math.sqrt(v / max) * (ramp.length - 1) + 0.5));
    const x0 = t0 + ci * step, y0 = h.p0 + ri * h.pStep;
    data.push([x0, y0, x0 + step, y0 + h.pStep, side > 0 ? k : 100 + k, v, side]);
  }
  const mids = h.mid.map((m, i) => [t0 + (i + 0.5) * step, m]);
  const walls = S.walls.filter((w) => (w.kind === 'APPEAR' || w.kind === 'DISAPPEAR') && w.t >= S.from * 1000 && w.t <= S.to * 1000 + 999);
  const wcol = (w) => (w.kind === 'APPEAR' ? '#efefef' : (w.cause === 'FILLED' || w.cause === 'PARTIAL') ? C.s4 : C.s7);
  const yMin = h.p0, yMax = h.p0 + h.rows * h.pStep;
  const opt = baseOpt();
  Object.assign(opt, {
    grid: { left: 8, right: 12, top: 10, bottom: 24, containLabel: true },
    tooltip: { trigger: 'item', confine: true, backgroundColor: '#222', borderColor: '#2e2e2e', textStyle: { color: C.text, fontSize: 12 },
      formatter: (p) => {
        const v = p.value;
        if (p.seriesIndex === 0) return `<div style="color:${C.text2}">${esc(tLabel(v[0]))}</div><b>${esc(fmt(v[5], 2))}</b> adet ${v[6] > 0 ? 'alış' : 'satış'}<br><span style="color:${C.text2}">${esc(fmt(v[1], 4))} – ${esc(fmt(v[3], 4))}</span>`;
        if (p.seriesIndex === 2) { const w = p.data.w; return `<div style="color:${C.text2}">${esc(tHMS(w.t))}</div><b>${w.side > 0 ? 'Alış' : 'Satış'} duvarı ${esc(w.kindTr)}</b> ${esc(w.causeTr || '')}<br>${esc(fmt(w.price, 4))} · ${esc(fmt(Math.max(w.qty, w.prev), 1))} adet · ${esc(fmt(w.notional, 0))} USDT`; }
        return `<div style="color:${C.text2}">${esc(tLabel(v[0]))}</div>Orta fiyat <b>${esc(fmt(v[1], 4))}</b>`;
      } },
    xAxis: timeAxis(0),
    yAxis: valAxis({ min: yMin, max: yMax, scale: false, axisLabel: { color: C.text2, formatter: (v) => fmt(v, 2) } }),
    series: [
      { type: 'custom', progressive: 5000, clip: true, encode: { x: [0, 2], y: [1, 3] }, data,
        renderItem: (params, a) => {
          const p1 = a.coord([a.value(0), a.value(3)]), p2 = a.coord([a.value(2), a.value(1)]);
          const ci = a.value(4);
          const shape = echarts.graphic.clipRectByRect(
            { x: p1[0], y: p1[1], width: Math.max(1, p2[0] - p1[0] + 0.6), height: Math.max(1, p2[1] - p1[1] + 0.6) },
            { x: params.coordSys.x, y: params.coordSys.y, width: params.coordSys.width, height: params.coordSys.height });
          return shape && { type: 'rect', shape, style: { fill: ci >= 100 ? RED[ci - 100] : BLUE[ci] } };
        } },
      lineSeries('Orta fiyat', mids, '#efefef', { lineStyle: { width: 1.5, color: '#efefef' }, sampling: undefined }),
      { type: 'scatter', symbol: 'diamond', symbolSize: 9, z: 5,
        data: walls.map((w) => ({ value: [w.t, w.price], w, itemStyle: { color: wcol(w), borderColor: C.surface, borderWidth: 1 } })) }
    ]
  });
  c.setOption(opt, { notMerge: true });
}

// ------------------------------------------------------------------ analiz
function table(id, head, rows) {
  const t = $(id); t.replaceChildren();
  const thead = el('thead'); const tr = el('tr');
  head.forEach((h) => tr.appendChild(el('th', h))); thead.appendChild(tr); t.appendChild(thead);
  const tb = el('tbody');
  for (const r of rows) {
    const row = el('tr');
    r.forEach((cell) => {
      if (cell && typeof cell === 'object') row.appendChild(el('td', cell.t, cell.c));
      else row.appendChild(el('td', cell));
    });
    tb.appendChild(row);
  }
  t.appendChild(tb);
}

async function loadAnalysis(force) {
  if (!force && S.live && Date.now() - S.lastAnalysis < 60000) return;
  S.lastAnalysis = Date.now();
  $('anMsg').textContent = 'Hesaplanıyor…';
  let a;
  try { a = await api(`/api/analysis?${symQ()}`); } catch (e) { $('anMsg').textContent = ''; return; }
  if (a.error) { $('anMsg').textContent = a.error; return; }
  $('anMsg').textContent = `${fmt(a.range.seconds, 0)} sn · emir defteri kapsaması %${fmt(a.range.coverage, 0)}`;
  const sm = $('summary'); sm.replaceChildren();
  sm.appendChild(el('b', 'Özet'));
  const ul = el('ul'); a.summary.forEach((s) => ul.appendChild(el('li', s))); sm.appendChild(ul);

  table('tCorr', ['Ufuk', 'Korelasyon', `Beta (${S.btcSymbol} %1 → ${short(S.sym)} %)`, 'Örnek'],
    a.corr.map((r) => [r.label, fmt(r.corr, 3), r.beta == null ? '—' : '%' + fmt(r.beta, 3), fmt(r.n, 0)]));

  const rows = [];
  for (const p of a.predict) {
    p.features.forEach((f, i) => rows.push([i === 0 ? `Sonraki ${p.h} sn` : '', { t: f.name, c: 'l' }, fmt(f.corr, 3), f.r2 == null ? '—' : '%' + fmt(f.r2 * 100, 2)]));
    rows.push(['', { t: 'Hepsi birlikte (çoklu R²)', c: 'l' }, '', p.multiR2 == null ? '—' : '%' + fmt(p.multiR2 * 100, 2)]);
  }
  table('tPred', ['Ufuk', 'Gösterge', 'Korelasyon', 'Açıklama gücü (R²)'], rows);

  table('tWalls', ['Olay', 'Adet', '+5 sn', '+30 sn', '+60 sn', '+5 dk', '60 sn sonra yükselen'],
    a.walls.length ? a.walls.map((g) => [{ t: g.group, c: 'l' }, fmt(g.n, 0), ...g.meanPct.map((v) => (v == null ? '—' : '%' + fmt(v, 3))), g.upPct60 == null ? '—' : '%' + fmt(g.upPct60, 0)])
      : [['Bu aralıkta duvar olayı yok', '', '', '', '', '', '']]);

  // Gecikme profili
  const lc = chart('chLag');
  const prof = a.lag.profile.filter((x) => x[1] != null);
  const lo = baseOpt();
  Object.assign(lo, {
    dataZoom: [],
    grid: { left: 8, right: 12, top: 16, bottom: 28, containLabel: true },
    xAxis: { type: 'value', name: 'gecikme (sn)', nameLocation: 'middle', nameGap: 22, nameTextStyle: { color: C.text2 },
      axisLine: { lineStyle: { color: C.axis } }, splitLine: { show: false }, axisLabel: { color: C.text2 } },
    yAxis: valAxis({ scale: false }),
    tooltip: Object.assign(baseOpt().tooltip, { formatter: (ps) => `<div style="color:${C.text2}">${ps[0].value[0]} sn</div><b>${esc(fmt(ps[0].value[1], 3))}</b> korelasyon` }),
    series: [lineSeries('Korelasyon', prof, C.s1, { sampling: undefined,
      markPoint: a.lag.peakLag == null ? undefined : { symbol: 'circle', symbolSize: 10, itemStyle: { color: C.s1, borderColor: C.surface, borderWidth: 2 },
        label: { color: C.text, position: 'top', formatter: () => `${a.lag.peakLag} sn` },
        data: [{ coord: [a.lag.peakLag, a.lag.peakCorr] }] } })]
  });
  lc.setOption(lo, { notMerge: true });

  // Olay çalışması
  const ec = chart('chEvent');
  $('evHint').textContent = a.event.count
    ? `${a.event.count} büyük BTC hareketi (10 sn'de ≥ %${fmt(a.event.thresholdPct, 3)}). Ortalama, yöne göre düzeltilmiş kümülatif hareket (%); 0 = BTC hareketinin bittiği an.`
    : 'Bu aralıkta yeterince büyük BTC hareketi yok.';
  const eo = baseOpt();
  Object.assign(eo, {
    dataZoom: [],
    legend: { top: 0, left: 0, textStyle: { color: C.text2 }, icon: 'roundRect', itemHeight: 3, itemWidth: 14 },
    grid: { left: 8, right: 12, top: 28, bottom: 28, containLabel: true },
    xAxis: { type: 'value', name: 'sn', nameLocation: 'middle', nameGap: 22, nameTextStyle: { color: C.text2 }, min: a.event.k[0], max: a.event.k[a.event.k.length - 1],
      axisLine: { lineStyle: { color: C.axis } }, splitLine: { show: false }, axisLabel: { color: C.text2 } },
    yAxis: valAxis({ axisLabel: { color: C.text2, formatter: (v) => '%' + fmt(v, 2) } }),
    tooltip: Object.assign(baseOpt().tooltip, { formatter: (ps) => `<div style="color:${C.text2}">${ps[0].value[0]} sn</div>` + ps.map((p) => `<div><b>%${esc(fmt(p.value[1], 3))}</b> <span style="color:${C.text2}">${esc(p.seriesName)}</span></div>`).join('') }),
    series: [
      lineSeries(short(S.sym), a.event.k.map((k, i) => [k, a.event.soxl[i]]), C.s1, { sampling: undefined }),
      lineSeries(S.btcSymbol, a.event.k.map((k, i) => [k, a.event.btc[i]]), C.s2, { sampling: undefined })
    ]
  });
  ec.setOption(eo, { notMerge: true });
}

// ------------------------------------------------------------------ semboller arası karşılaştırma
function mainH(seg) {
  if (!seg) return null;
  const h1 = seg.corr.find((x) => x.h === 60);
  if (h1 && h1.n >= 10 && h1.corr != null) return h1;
  const h5 = seg.corr.find((x) => x.h === 300);
  return h5 && h5.corr != null ? h5 : null;
}
function corrCell(seg) {
  const h = mainH(seg);
  return h ? fmt(h.corr, 2) + (h.h === 300 ? ' (5 dk)' : '') : '—';
}
function leadTxt(seg, refName, focusName) {
  if (!seg || seg.peakLag == null || seg.peakCorr == null || seg.peakCorr <= 0.05) return '—';
  const k = seg.peakLag;
  return k > 0 ? `${refName} ${k} sn önde` : (k < 0 ? `${focusName} ${-k} sn önde` : 'Aynı anda');
}

function renderCompare(refs, res, focus) {
  const fN = short(focus);
  const rows = refs.map((r) => {
    const c = res[r], n = short(r);
    if (!c) return [n, { t: '…', c: 'l' }, '', '', '', '', ''];
    if (c.error) return [n, { t: c.error, c: 'l' }, '', '', '', '', ''];
    const seg = (k) => c.segments.find((x) => x.key === k);
    const all = seg('all'), h = mainH(all);
    return [n, { t: leadTxt(all, n, fN), c: 'lead l' }, corrCell(all), h && h.beta != null ? fmt(h.beta, 2) : '—',
      corrCell(seg('us')), corrCell(seg('off')), c.refChangePct == null ? '—' : '%' + fmt(c.refChangePct, 2)];
  });
  table('tCmp', ['Sembol', 'Önde olan', 'Kor. (1 dk)', `Beta (→ ${fN})`, 'ABD seansı', 'Seans dışı', 'Değişim'], rows);

  // Gecikme profilleri: her referans için bir çizgi
  const lc = chart('chCmpLag');
  const lines = refs.filter((r) => res[r] && !res[r].error).map((r) => {
    const all = res[r].segments.find((x) => x.key === 'all');
    const color = overColor(r);
    return lineSeries(short(r), all.profile.filter((x) => x[1] != null), color, { sampling: undefined, lineStyle: { width: 1.5, color } });
  });
  const lo = baseOpt();
  Object.assign(lo, {
    dataZoom: [],
    legend: { top: 0, left: 0, textStyle: { color: C.text2 }, icon: 'roundRect', itemHeight: 3, itemWidth: 14 },
    grid: { left: 8, right: 12, top: 28, bottom: 28, containLabel: true },
    xAxis: { type: 'value', name: 'gecikme (sn)', nameLocation: 'middle', nameGap: 22, nameTextStyle: { color: C.text2 }, min: -30, max: 30,
      axisLine: { lineStyle: { color: C.axis } }, splitLine: { show: false }, axisLabel: { color: C.text2 } },
    yAxis: valAxis({ scale: false }),
    tooltip: Object.assign(baseOpt().tooltip, { formatter: (ps) => `<div style="color:${C.text2}">${ps[0].value[0]} sn</div>` +
      ps.map((p) => `<div><span style="display:inline-block;width:12px;height:2px;background:${p.color};vertical-align:middle;margin-right:6px"></span><b>${esc(fmt(p.value[1], 3))}</b> <span style="color:${C.text2}">${esc(p.seriesName)}</span></div>`).join('') }),
    series: lines
  });
  lc.setOption(lo, { notMerge: true });

  // Sembol başına düz Türkçe özet (en güçlü ilişki açık)
  const box = $('cmpSummary'); box.replaceChildren();
  let best = null, bestC = -2;
  for (const r of refs) {
    const c = res[r]; if (!c || c.error) continue;
    const h = mainH(c.segments.find((x) => x.key === 'all'));
    if (h && h.corr > bestC) { bestC = h.corr; best = r; }
  }
  for (const r of refs) {
    const c = res[r]; if (!c || c.error || !c.summary) continue;
    const d = el('details', null, 'cmp summary'); if (r === best) d.open = true;
    const all = c.segments.find((x) => x.key === 'all');
    d.appendChild(el('summary', `${fN} ↔ ${short(r)} · korelasyon ${corrCell(all)} · ${leadTxt(all, short(r), fN)}`));
    const ul = el('ul'); c.summary.forEach((x) => ul.appendChild(el('li', x))); d.appendChild(ul);
    box.appendChild(d);
  }
}

async function loadCompare(force) {
  const card = $('tCmp').closest('.card');
  const refs = others();
  card.classList.toggle('hidden', refs.length === 0);
  if (!refs.length) return;
  // Canlıda periyodik yenile: uzun aralıklar ağır olduğu için daha seyrek
  const every = S.to - S.from > 4 * 3600 ? 600000 : 120000;
  if (!force && (!S.live || Date.now() - S.cmpLast < every)) return;
  S.cmpLast = Date.now();
  const gen = ++S.cmpGen;
  const focus = S.sym, from = S.from, to = S.to;
  if (to - from + 1 > 3 * 86400) {
    $('cmpMsg').textContent = 'Karşılaştırma için en fazla 3 günlük aralık seçin.';
    table('tCmp', [], []); $('cmpSummary').replaceChildren(); chart('chCmpLag').clear();
    return;
  }
  const res = {};
  let i = 0;
  for (const r of refs) {
    $('cmpMsg').textContent = `Hesaplanıyor… (${++i}/${refs.length})`;
    try { res[r] = await api(`/api/compare?sym=${encodeURIComponent(focus)}&ref=${encodeURIComponent(r)}&from=${from}&to=${to}`); }
    catch (e) { res[r] = { error: 'Alınamadı' }; }
    if (gen !== S.cmpGen) return; // bu arada odak/aralık değişti
    renderCompare(refs, res, focus);
  }
  const any = refs.map((r) => res[r]).find((c) => c && !c.error);
  $('cmpMsg').textContent = any
    ? `${short(focus)} bu aralıkta %${fmt(any.targetChangePct, 2)} · ${fmt(to - from + 1, 0)} sn · korelasyon ve beta 1 dk getirilerle`
    : '';
}

// ------------------------------------------------------------------ listeler
async function loadList() {
  const q = symQ();
  try {
    if (S.list === 'walls') {
      const w = await api(`/api/walls?${q}`); S.walls = w.events;
      table('tList', ['Saat', 'Taraf', 'Fiyat', 'Olay', 'Miktar', 'USDT', 'Neden', 'Uzaklık'],
        S.walls.map((e) => [tHMS(e.t), { t: e.side > 0 ? 'Alış' : 'Satış', c: e.side > 0 ? 'buy' : 'sell' }, fmt(e.price, 4), e.kindTr,
          fmt(e.kind === 'DISAPPEAR' ? e.prev : e.qty, 2), fmt(e.notional, 0), e.causeTr || '', '%' + fmt(e.dist, 2)]));
    } else if (S.list === 'trades') {
      const t = await api(`/api/trades/large?${q}`);
      table('tList', ['Saat', 'Yön', 'Fiyat', 'Miktar', 'USDT'],
        t.trades.map((x) => [tHMS(x.t), { t: x.buy ? 'Alış' : 'Satış', c: x.buy ? 'buy' : 'sell' }, fmt(x.price, 4), fmt(x.qty, 3), fmt(x.qty * x.price, 0)]));
    } else if (S.list === 'gaps') {
      const g = await api(`/api/gaps?${q}`);
      const kinds = { kitap: 'Emir defteri yok', baglanti: 'Bağlantı kesildi', servis: 'Servis kapalıydı' };
      table('tList', ['Başlangıç', 'Bitiş', 'Süre', 'Tür', 'Açıklama', 'Tamamlanan işlem'],
        g.gaps.map((x) => [tDMHM(x.start * 1000) + ':' + pad(new Date(x.start * 1000).getSeconds()), tHMS(x.end * 1000), fmt(x.end - x.start + 1, 0) + ' sn',
          kinds[x.kind] || x.kind, { t: x.reason, c: 'l' }, fmt(x.filled, 0)]));
    } else {
      const l = await api('/api/logs');
      table('tList', ['Saat', 'Mesaj'], l.logs.map((x) => [tDMHM(x.t) + ':' + pad(new Date(x.t).getSeconds()), { t: x.msg, c: 'l' }]));
    }
  } catch (e) { /* yetki vb. */ }
}

// ------------------------------------------------------------------ yükleme
async function load() {
  computeRange();
  if (S.loading) return;
  S.loading = true;
  document.querySelectorAll('.card').forEach((c) => c.classList.add('loading'));
  try {
    const span = S.to - S.from;
    const q = symQ();
    const reqs = [api(`/api/series?${q}`), api(`/api/walls?${q}`)];
    if (span > 3 * 86400) {
      reqs.push(api(`/api/klines?${q}`), api(`/api/klines?sym=btc&from=${S.from}&to=${S.to}`));
    }
    S.over = {};
    const ovP = Promise.all(others().filter((x) => S.overSel.includes(x)).map(loadOverlay));
    const [ser, walls, ka, kb] = await Promise.all(reqs);
    S.series = ser; S.walls = walls.events;
    S.klines = ka ? { a: ka.k, b: kb.k } : null;
    drawPrice(true); drawImb(); drawVol();
    ovP.then(() => drawPrice(false));
    echarts.connect([chart('chPrice'), chart('chImb'), chart('chVol'), chart('chHeat')]);
    loadHeat();
    loadAnalysis(true);
    loadCompare(true);
    loadList();
  } catch (e) {
    console.error(e);
  } finally {
    S.loading = false;
    document.querySelectorAll('.card').forEach((c) => c.classList.remove('loading'));
  }
}

// ------------------------------------------------------------------ canlı
const LIVE_COLS = ['p', 'btc', 'imb', 'i05', 'i1', 'i2', 'bid1', 'ask1', 'bid2', 'ask2', 'spread', 'buy', 'sell', 'bbuy', 'bsell', 'ok'];
let redrawPending = false, redrawAll = false;
function scheduleRedraw(all) {
  redrawAll = redrawAll || all;
  if (redrawPending) return;
  redrawPending = true;
  requestAnimationFrame(() => {
    redrawPending = false;
    drawPrice(false);
    if (redrawAll) { drawImb(); drawVol(); $('rangeInfo').textContent = `Canlı · ${tDMHM(S.from * 1000)} → ${tHMS(S.to * 1000)}`; }
    redrawAll = false;
  });
}
// Karşılaştırma sembolünün canlı fiyatı: çizgiye ekle
function onOverTick(sym, row) {
  const o = S.over[sym];
  if (!S.live || !o || o.res !== 1 || row.p == null) return;
  if (o.t.length && row.t <= o.t[o.t.length - 1]) return;
  o.t.push(row.t); o.p.push(row.p);
  while (o.t.length && o.t[0] < S.from) { o.t.shift(); o.p.shift(); }
  scheduleRedraw(false);
}

function onTick(row) {
  if (!S.live || !S.series || S.series.res !== 1) return;
  const s = S.series;
  if (s.t.length && row.t <= s.t[s.t.length - 1]) return;
  s.t.push(row.t);
  for (const k of LIVE_COLS) (s[k] || (s[k] = [])).push(row[k] == null ? null : row[k]);
  S.to = row.t; S.from = S.to - S.dur + 1;
  while (s.t.length && s.t[0] < S.from) { s.t.shift(); for (const k of LIVE_COLS) s[k].shift(); }
  if (row.walls && row.walls.length) S.walls = row.walls.concat(S.walls).slice(0, 2000);
  scheduleRedraw(true);
  if (Date.now() - S.lastHeat > 20000) loadHeat();
  loadAnalysis(false);
  loadCompare(false);
  if (S.list === 'walls' && row.walls && row.walls.length) loadList();
}

function connectWs() {
  const proto = location.protocol === 'https:' ? 'wss' : 'ws';
  const ws = new WebSocket(`${proto}://${location.host}/ws/live`);
  S.ws = ws;
  ws.onopen = () => {
    // Yeniden bağlandıysak arada kaçan (ve sunucuda tamamlanan) veriyi yeniden çek
    if (S.wsEverOpen && S.live) load();
    S.wsEverOpen = true;
  };
  ws.onmessage = (ev) => {
    S.wsLastMsg = Date.now();
    try {
      const m = JSON.parse(ev.data);
      if (m.status) {
        // Sunucu bir boşluğu doldurmayı bitirdiyse grafiği yenile
        if (S.status && S.status.backfill && !m.status.backfill && S.live) setTimeout(load, 1500);
        renderStatus(m.status);
      }
      if (m.row) { if (!m.sym || m.sym === S.sym) onTick(m.row); else onOverTick(m.sym, m.row); }
    } catch (e) { /* yok say */ }
  };
  ws.onclose = () => { if (S.ws === ws) S.ws = null; setTimeout(connectWs, 3000); };
  S.wsLastMsg = Date.now();
}
// Yarı açık bağlantı bekçisi: 15 sn'dir mesaj yoksa soketi kapatıp yeniden bağlan
setInterval(() => {
  if (S.ws && S.ws.readyState === 1 && Date.now() - (S.wsLastMsg || 0) > 15000) {
    try { S.ws.close(); } catch (e) { /* */ }
    S.ws = null;
  }
}, 5000);

setInterval(async () => {
  if (S.ws && S.ws.readyState === 1) return;
  try { renderStatus(await api('/api/status')); } catch (e) { /* */ }
}, 10000);
// Canlı modda daha uzun aralıklar (1 sn'den büyük çözünürlük) için periyodik yenileme
setInterval(() => { if (S.live && S.series && S.series.res !== 1 && !document.hidden) load(); }, 60000);

// Sekme arka plandayken canlı akış kaçmış olabilir: görünür olunca yenile
document.addEventListener('visibilitychange', () => { if (!document.hidden && S.live && started) load(); });

let started = false;
async function start() {
  if (started) return;
  started = true;
  heatLegend();
  await initSymbols();
  try { renderStatus(await api('/api/status')); } catch (e) { started = false; return; }
  await load();
  connectWs();
}

(async function init() {
  initControls();
  try {
    const me = await (await fetch('/api/me', { credentials: 'same-origin' })).json();
    if (me.auth) start(); else showLogin();
  } catch (e) { showLogin(); }
})();
