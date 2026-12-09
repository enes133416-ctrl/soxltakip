package com.soxltakip.web

import com.soxltakip.core.Analysis
import com.soxltakip.core.BookMetrics
import com.soxltakip.core.Compare
import com.soxltakip.core.HeatmapBuilder
import com.soxltakip.core.Js
import com.soxltakip.core.Series
import com.soxltakip.core.SummaryRow
import com.soxltakip.core.WallEvent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** API yanıtlarını üreten saf fonksiyonlar (Ktor'dan bağımsız, test edilebilir). */
class ApiJson(
    private val repo: DataRepository,
    private val status: StatusProvider,
    val symbol: String = status.mainSymbol()
) {

    companion object {
        /** Ağır hesaplar (analiz, karşılaştırma) aynı anda tek tane çalışsın: tabletin belleğini korur. */
        private val HEAVY = Any()
        const val MAX_ANALYSIS_SPAN = 3L * 24 * 3600
        const val MAX_HEATMAP_SPAN = 24L * 3600

        fun resolutionFor(span: Long): Int = when {
            span <= 2 * 3600 -> 1
            span <= 12 * 3600 -> 10
            span <= 3 * 24 * 3600 -> 60
            else -> 300
        }
    }

    private val cache = object : LinkedHashMap<String, Pair<Long, String>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, String>>?) = size > 24
    }

    /** Geçmiş aralıklar kalıcı, canlıya yakın aralıklar 30 sn önbelleklenir. */
    private fun cached(key: String, to: Long, compute: () -> String): String {
        val nowSec = System.currentTimeMillis() / 1000
        val final = to < nowSec - 120
        synchronized(cache) {
            val c = cache[key]
            if (c != null && (c.first == Long.MAX_VALUE || System.currentTimeMillis() - c.first < 30_000)) return c.second
        }
        val v = compute()
        synchronized(cache) { cache[key] = (if (final) Long.MAX_VALUE else System.currentTimeMillis()) to v }
        return v
    }

    /** priceOnly: yalnızca zaman ve fiyat (karşılaştırma çizgileri için hafif yanıt). */
    fun series(from: Long, to: Long, priceOnly: Boolean = false): String {
        val span = to - from + 1
        val res = resolutionFor(span)
        val rows = if (res == 1) repo.summaryRows(from, to) else repo.summaryAgg(from, to, res)
        val sb = StringBuilder(rows.size * 120 + 256)
        sb.append("{\"res\":").append(res).append(",\"from\":").append(from).append(",\"to\":").append(to)
        sb.append(",\"symbol\":").append(Js.quote(symbol)).append(",\"btcSymbol\":").append(Js.quote(status.btcSymbol()))
        fun col(name: String, digits: Int, f: (SummaryRow) -> Double) {
            sb.append(",\"").append(name).append("\":[")
            for ((i, r) in rows.withIndex()) { if (i > 0) sb.append(','); Js.appendNum(sb, f(r), digits) }
            sb.append(']')
        }
        sb.append(",\"t\":[")
        for ((i, r) in rows.withIndex()) { if (i > 0) sb.append(','); sb.append(r.ts) }
        sb.append(']')
        col("p", 6) { if (it.bookOk && it.mid > 0) it.mid else it.lastPrice }
        if (priceOnly) { sb.append('}'); return sb.toString() }
        col("btc", 2) { it.btcPrice }
        col("imb", 4) { it.imbalance }
        col("i05", 4) { if (it.bookOk) BookMetrics.imbalance(it.bid05, it.ask05) else Double.NaN }
        col("i1", 4) { if (it.bookOk) BookMetrics.imbalance(it.bid1, it.ask1) else Double.NaN }
        col("i2", 4) { if (it.bookOk) BookMetrics.imbalance(it.bid2, it.ask2) else Double.NaN }
        col("bid1", 3) { it.bid1 }
        col("ask1", 3) { it.ask1 }
        col("bid2", 3) { it.bid2 }
        col("ask2", 3) { it.ask2 }
        col("spread", 6) { it.spread }
        col("buy", 4) { it.buyVol }
        col("sell", 4) { it.sellVol }
        col("bbuy", 5) { it.btcBuyVol }
        col("bsell", 5) { it.btcSellVol }
        col("ok", 0) { if (it.bookOk) 1.0 else 0.0 }
        sb.append('}')
        return sb.toString()
    }

    fun klines(symbol: String, fromMs: Long, toMs: Long): String {
        val ks = repo.klines(symbol, fromMs, toMs)
        val sb = StringBuilder(ks.size * 64 + 64)
        sb.append("{\"symbol\":").append(Js.quote(symbol)).append(",\"k\":[")
        for ((i, k) in ks.withIndex()) {
            if (i > 0) sb.append(',')
            sb.append('[').append(k.openTime).append(',')
            Js.appendNum(sb, k.open); sb.append(','); Js.appendNum(sb, k.high); sb.append(',')
            Js.appendNum(sb, k.low); sb.append(','); Js.appendNum(sb, k.close); sb.append(',')
            Js.appendNum(sb, k.volume, 4); sb.append(','); Js.appendNum(sb, k.takerBuyVolume, 4); sb.append(']')
        }
        sb.append("]}")
        return sb.toString()
    }

    fun walls(fromMs: Long, toMs: Long, limit: Int = 500): String {
        val ev = repo.wallEvents(fromMs, toMs, limit)
        val sb = StringBuilder(ev.size * 160 + 32)
        sb.append("{\"events\":[")
        for ((i, e) in ev.withIndex()) {
            if (i > 0) sb.append(',')
            wallJson(sb, e)
        }
        sb.append("]}")
        return sb.toString()
    }

    private fun wallJson(sb: StringBuilder, e: WallEvent) {
        sb.append("{\"t\":").append(e.tsMs).append(",\"side\":").append(e.side)
        sb.append(",\"price\":"); Js.appendNum(sb, e.price, 8)
        sb.append(",\"kind\":").append(Js.quote(e.kind.name)).append(",\"kindTr\":").append(Js.quote(e.kind.tr))
        sb.append(",\"qty\":"); Js.appendNum(sb, e.qty, 3)
        sb.append(",\"prev\":"); Js.appendNum(sb, e.prevQty, 3)
        sb.append(",\"notional\":"); Js.appendNum(sb, e.notional, 0)
        sb.append(",\"cause\":").append(Js.quote(e.cause.name)).append(",\"causeTr\":").append(Js.quote(e.cause.tr))
        sb.append(",\"traded\":"); Js.appendNum(sb, e.tradedQty, 3)
        sb.append(",\"dist\":"); Js.appendNum(sb, e.distPct, 3)
        sb.append('}')
    }

    fun largeTrades(fromMs: Long, toMs: Long, limit: Int = 100): String {
        val ts = repo.largeTrades(fromMs, toMs, limit)
        val sb = StringBuilder(ts.size * 80 + 32)
        sb.append("{\"trades\":[")
        for ((i, t) in ts.withIndex()) {
            if (i > 0) sb.append(',')
            sb.append("{\"id\":").append(t.id).append(",\"t\":").append(t.timeMs)
            sb.append(",\"price\":"); Js.appendNum(sb, t.price, 8)
            sb.append(",\"qty\":"); Js.appendNum(sb, t.qty, 4)
            sb.append(",\"buy\":").append(t.isBuy).append('}')
        }
        sb.append("]}")
        return sb.toString()
    }

    fun gaps(from: Long, to: Long): String {
        val gs = repo.gaps(from, to)
        val sb = StringBuilder(gs.size * 100 + 32)
        sb.append("{\"gaps\":[")
        for ((i, g) in gs.withIndex()) {
            if (i > 0) sb.append(',')
            sb.append("{\"start\":").append(g.startTs).append(",\"end\":").append(g.endTs)
                .append(",\"kind\":").append(Js.quote(g.kind)).append(",\"reason\":").append(Js.quote(g.reason))
                .append(",\"filled\":").append(g.filledTrades).append('}')
        }
        sb.append("]}")
        return sb.toString()
    }

    fun analysis(from: Long, to: Long): String {
        if (to - from + 1 > MAX_ANALYSIS_SPAN) return "{\"error\":\"Analiz için en fazla 3 günlük aralık seçin.\"}"
        if (to <= from) return "{\"error\":\"Geçersiz aralık\"}"
        return cached("a:$from:$to", to) {
            synchronized(HEAVY) {
                val s = loadSeries(from, to)
                val walls = repo.wallEvents(from * 1000, to * 1000 + 999, 200_000)
                Analysis.toJson(Analysis.run(s, walls, Js.short(symbol), Js.short(status.btcSymbol()))).toString()
            }
        }
    }

    fun loadSeries(from: Long, to: Long): Series {
        val s = Series(from, (to - from + 1).toInt())
        repo.forEachSummary(from, to) { s.put(it) }
        return s.finish()
    }

    /** Bu sembolü (hedef) başka bir sembolle (referans) karşılaştırır. */
    fun compare(ref: ApiJson, from: Long, to: Long): String {
        if (to - from + 1 > MAX_ANALYSIS_SPAN) return "{\"error\":\"Karşılaştırma için en fazla 3 günlük aralık seçin.\"}"
        if (to <= from) return "{\"error\":\"Geçersiz aralık\"}"
        return cached("c:${ref.symbol}:$from:$to", to) {
            synchronized(HEAVY) {
                val pair = Compare.pair(from, to, loadSeries(from, to), ref.loadSeries(from, to))
                Compare.toJson(Compare.run(pair, Js.short(symbol), Js.short(ref.symbol))).toString()
            }
        }
    }

    fun heatmap(from: Long, to: Long): String {
        if (to - from + 1 > MAX_HEATMAP_SPAN) return "{\"error\":\"Isı haritası için en fazla 24 saat seçin.\"}"
        return cached("h:$from:$to", to) {
            val range = repo.midRange(from, to) ?: return@cached "{\"error\":\"Bu aralıkta emir defteri verisi yok.\"}"
            val band = status.bandPct() / 100.0
            val b = HeatmapBuilder(from, to, 240, range.first * (1 - band), range.second * (1 + band), 160, status.tickSize(symbol))
            repo.forEachSnapshot(from, to) { ts, mid, blob -> b.add(ts, mid, blob) }
            b.toJson()
        }
    }

    // ---------- CSV ----------
    private val iso = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
    private val isoMs = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

    private fun d(v: Double): String = if (v.isNaN() || v.isInfinite()) "" else v.toString()

    fun csv(type: String, from: Long, to: Long, out: Appendable) {
        when (type) {
            "summary" -> {
                out.append("zaman,ts,kitap_ok,best_bid,best_ask,mid,spread,bid_toplam,ask_toplam,imbalance,bid_05,ask_05,bid_1,ask_1,bid_2,ask_2,alis_hacmi,satis_hacmi,alis_sayisi,satis_sayisi,en_buyuk_islem,en_buyuk_alis_mi,son_fiyat,btc_fiyat,btc_alis,btc_satis\n")
                repo.forEachSummary(from, to) { r ->
                    out.append(iso.format(Instant.ofEpochSecond(r.ts))).append(',').append(r.ts.toString()).append(',')
                        .append(if (r.bookOk) "1" else "0")
                    for (v in doubleArrayOf(r.bestBid, r.bestAsk, r.mid, r.spread, r.bidTotal, r.askTotal, r.imbalance,
                        r.bid05, r.ask05, r.bid1, r.ask1, r.bid2, r.ask2, r.buyVol, r.sellVol)) out.append(',').append(d(v))
                    out.append(',').append(r.buyCnt.toString()).append(',').append(r.sellCnt.toString())
                        .append(',').append(d(r.maxTrade)).append(',').append(if (r.maxTradeBuy) "1" else "0")
                    for (v in doubleArrayOf(r.lastPrice, r.btcPrice, r.btcBuyVol, r.btcSellVol)) out.append(',').append(d(v))
                    out.append('\n')
                }
            }
            "trades" -> {
                out.append("zaman,ts_ms,agg_id,fiyat,miktar,yon\n")
                repo.forEachTrade(from * 1000, to * 1000 + 999) { t ->
                    out.append(isoMs.format(Instant.ofEpochMilli(t.timeMs))).append(',').append(t.timeMs.toString()).append(',')
                        .append(t.id.toString()).append(',').append(d(t.price)).append(',').append(d(t.qty)).append(',')
                        .append(if (t.isBuy) "alis" else "satis").append('\n')
                }
            }
            "walls" -> {
                out.append("zaman,ts_ms,taraf,fiyat,olay,miktar,onceki_miktar,usdt,neden,islem_miktari,mesafe_yuzde\n")
                for (e in repo.wallEvents(from * 1000, to * 1000 + 999, 1_000_000).sortedBy { it.tsMs }) {
                    out.append(isoMs.format(Instant.ofEpochMilli(e.tsMs))).append(',').append(e.tsMs.toString()).append(',')
                        .append(if (e.side > 0) "alis" else "satis").append(',').append(d(e.price)).append(',')
                        .append(e.kind.tr).append(',').append(d(e.qty)).append(',').append(d(e.prevQty)).append(',')
                        .append(d(Js.round(e.notional, 2))).append(',').append(e.cause.tr).append(',').append(d(e.tradedQty))
                        .append(',').append(d(Js.round(e.distPct, 4))).append('\n')
                }
            }
            "klines" -> {
                out.append("sembol,zaman,acilis_ms,acilis,yuksek,dusuk,kapanis,hacim,alici_hacmi,islem_sayisi\n")
                for (sym in listOf(symbol, status.btcSymbol())) {
                    for (k in repo.klines(sym, from * 1000, to * 1000)) {
                        out.append(sym).append(',').append(iso.format(Instant.ofEpochMilli(k.openTime))).append(',')
                            .append(k.openTime.toString()).append(',').append(d(k.open)).append(',').append(d(k.high)).append(',')
                            .append(d(k.low)).append(',').append(d(k.close)).append(',').append(d(k.volume)).append(',')
                            .append(d(k.takerBuyVolume)).append(',').append(k.trades.toString()).append('\n')
                    }
                }
            }
            else -> out.append("bilinmeyen tür\n")
        }
    }

    fun logs(limit: Int = 200): String {
        val ls = repo.logs(limit)
        val sb = StringBuilder()
        sb.append("{\"logs\":[")
        for ((i, l) in ls.withIndex()) {
            if (i > 0) sb.append(',')
            sb.append("{\"t\":").append(l.first).append(",\"msg\":").append(Js.quote(l.second)).append('}')
        }
        sb.append("]}")
        return sb.toString()
    }
}
