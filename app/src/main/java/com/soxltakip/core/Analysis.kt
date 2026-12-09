package com.soxltakip.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.abs
import kotlin.math.ln

/** Saniyelik yoğun (her saniye bir hücre) seri. Eksik değerler NaN. */
class Series(val start: Long, val n: Int) {
    /** SOXLB fiyatı: kitap varsa orta fiyat, yoksa son işlem fiyatı (ileri taşınmış). */
    val price = DoubleArray(n) { Double.NaN }
    /** Sadece kitap senkronken orta fiyat. */
    val mid = DoubleArray(n) { Double.NaN }
    val btc = DoubleArray(n) { Double.NaN }
    val imbTotal = DoubleArray(n) { Double.NaN }
    val imb05 = DoubleArray(n) { Double.NaN }
    val imb1 = DoubleArray(n) { Double.NaN }
    val imb2 = DoubleArray(n) { Double.NaN }

    fun idx(ts: Long): Int = (ts - start).toInt()

    /** Bir satırı seriye yerleştirir (fiyat taşıma için sonra [finish] çağrılmalı). */
    fun put(r: SummaryRow) {
        val i = (r.ts - start).toInt()
        if (i < 0 || i >= n) return
        if (r.bookOk && r.mid > 0) {
            mid[i] = r.mid
            price[i] = r.mid
            imbTotal[i] = r.imbalance
            imb05[i] = BookMetrics.imbalance(r.bid05, r.ask05)
            imb1[i] = BookMetrics.imbalance(r.bid1, r.ask1)
            imb2[i] = BookMetrics.imbalance(r.bid2, r.ask2)
        } else if (r.lastPrice > 0) {
            price[i] = r.lastPrice
        }
        if (r.btcPrice > 0) btc[i] = r.btcPrice
    }

    /** Fiyatları en fazla maxStaleSec kadar ileri taşır. */
    fun finish(maxStaleSec: Int = 600): Series {
        ffill(price, maxStaleSec)
        ffill(btc, maxStaleSec)
        return this
    }

    companion object {
        fun fromRows(from: Long, to: Long, rows: List<SummaryRow>, maxStaleSec: Int = 600): Series {
            val s = Series(from, (to - from + 1).toInt().coerceAtLeast(0))
            for (r in rows) s.put(r)
            return s.finish(maxStaleSec)
        }

        fun ffill(a: DoubleArray, maxStale: Int) {
            var last = Double.NaN
            var age = 0
            for (i in a.indices) {
                if (!a[i].isNaN()) { last = a[i]; age = 0 } else {
                    age++
                    if (!last.isNaN() && age <= maxStale) a[i] = last
                }
            }
        }
    }
}

object Analysis {

    val HORIZONS = intArrayOf(1, 10, 60, 300)
    val HORIZON_LABELS = arrayOf("1 sn", "10 sn", "1 dk", "5 dk")
    val PREDICT_H = intArrayOf(5, 30, 60)
    val WALL_H = intArrayOf(5, 30, 60, 300)

    class HorizonStat(val h: Int, val corr: Double, val beta: Double, val n: Int)
    class LagStat(val profile: List<Pair<Int, Double>>, val peakLag: Int?, val peakCorr: Double, val window: Int)
    class EventStudy(
        val count: Int, val thresholdPct: Double, val ks: IntArray,
        val soxl: DoubleArray, val btc: DoubleArray, val halfTime: Int?, val passThrough: Double
    )
    class FeatureStat(val name: String, val corr: Double, val r2: Double)
    class PredictStat(val h: Int, val n: Int, val features: List<FeatureStat>, val multiR2: Double)
    class WallGroupStat(val group: String, val n: Int, val meanPct: DoubleArray, val upPct60: Double)

    class Result(
        val from: Long, val to: Long, val seconds: Int, val coverage: Double,
        val priceChangePct: Double, val btcChangePct: Double,
        val horizons: List<HorizonStat>, val lag: LagStat, val event: EventStudy,
        val predict: List<PredictStat>, val walls: List<WallGroupStat>, val summary: List<String>,
        val name: String = "SOXLB", val refName: String = "BTC"
    )

    fun logRet(a: DoubleArray, h: Int): DoubleArray {
        val r = DoubleArray(a.size) { Double.NaN }
        for (t in h until a.size) {
            val p0 = a[t - h]; val p1 = a[t]
            if (p0 > 0 && p1 > 0) r[t] = ln(p1 / p0)
        }
        return r
    }

    /** Örtüşmeyen h saniyelik getirilerle korelasyon ve beta. */
    fun horizonStat(s: Series, h: Int): HorizonStat {
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
        var t = 0
        while (t + h < s.n) {
            val b0 = s.btc[t]; val b1 = s.btc[t + h]; val p0 = s.price[t]; val p1 = s.price[t + h]
            if (b0 > 0 && b1 > 0 && p0 > 0 && p1 > 0) { xs.add(ln(b1 / b0)); ys.add(ln(p1 / p0)) }
            t += h
        }
        val c = Stats.corr(xs, ys)
        return HorizonStat(h, c.r, c.beta, c.n)
    }

    /**
     * Gecikme profili: corr(BTC w-sn getirisi [t-w,t], SOXLB w-sn getirisi [t+k-w, t+k]).
     * Pozitif k → SOXLB, BTC'den k saniye sonra hareket ediyor.
     */
    fun lagProfile(s: Series, minLag: Int = -10, maxLag: Int = 60, w: Int = 5): LagStat {
        val rb = logRet(s.btc, w)
        val rs = logRet(s.price, w)
        val prof = ArrayList<Pair<Int, Double>>()
        var best: Int? = null
        var bestC = Double.NEGATIVE_INFINITY
        val n = s.n
        for (k in minLag..maxLag) {
            // Dizi ayırmadan tek geçişte Pearson korelasyonu
            var cnt = 0; var sx = 0.0; var sy = 0.0; var sxx = 0.0; var syy = 0.0; var sxy = 0.0
            val t0 = maxOf(0, -k); val t1 = minOf(n, n - k)
            for (t in t0 until t1) {
                val x = rb[t]; val y = rs[t + k]
                if (x.isNaN() || y.isNaN()) continue
                cnt++; sx += x; sy += y; sxx += x * x; syy += y * y; sxy += x * y
            }
            var r = Double.NaN
            if (cnt >= 3) {
                val vx = sxx - sx * sx / cnt; val vy = syy - sy * sy / cnt
                if (vx > 0 && vy > 0) r = (sxy - sx * sy / cnt) / kotlin.math.sqrt(vx * vy)
            }
            prof.add(k to r)
            if (!r.isNaN() && cnt >= 30 && r > bestC) { bestC = r; best = k }
        }
        return LagStat(prof, best, if (best == null) Double.NaN else bestC, w)
    }

    /**
     * Olay çalışması: BTC'nin 10 sn içindeki büyük hareketleri (en büyük %2, en az %0.05),
     * hareket başlangıcından itibaren SOXLB'nin işaret-düzeltilmiş kümülatif tepkisi.
     */
    fun eventStudy(s: Series, move: Int = 10, pre: Int = 10, post: Int = 120): EventStudy {
        val rb = logRet(s.btc, move)
        val absR = DoubleArray(rb.size) { abs(rb[it]) }
        val q = Stats.quantile(absR, 0.98)
        val thr = maxOf(if (q.isNaN()) Double.POSITIVE_INFINITY else q, 0.0005)
        val ks = IntArray(pre + post + 1) { it - pre }
        val sumS = DoubleArray(ks.size); val cntS = IntArray(ks.size)
        val sumB = DoubleArray(ks.size); val cntB = IntArray(ks.size)
        var last = -1_000_000
        var count = 0
        for (t in move until s.n) {
            val r = rb[t]
            if (r.isNaN() || abs(r) < thr || t - last < 60) continue
            val base = t - move
            val p0 = s.price[base]; val b0 = s.btc[base]
            if (!(p0 > 0 && b0 > 0)) continue
            last = t; count++
            val sign = if (r > 0) 1.0 else -1.0
            for ((i, k) in ks.withIndex()) {
                val j = t + k
                if (j < 0 || j >= s.n) continue
                val p = s.price[j]; val b = s.btc[j]
                if (p > 0) { sumS[i] += sign * ln(p / p0) * 100; cntS[i]++ }
                if (b > 0) { sumB[i] += sign * ln(b / b0) * 100; cntB[i]++ }
            }
        }
        val avgS = DoubleArray(ks.size) { if (cntS[it] > 0) sumS[it] / cntS[it] else Double.NaN }
        val avgB = DoubleArray(ks.size) { if (cntB[it] > 0) sumB[it] / cntB[it] else Double.NaN }
        // Son 30 saniyenin ortalaması "nihai tepki" kabul edilir.
        val tail = avgS.takeLast(30).filter { !it.isNaN() }
        val finalS = if (tail.isEmpty()) Double.NaN else tail.average()
        val tailB = avgB.takeLast(30).filter { !it.isNaN() }
        val finalB = if (tailB.isEmpty()) Double.NaN else tailB.average()
        var half: Int? = null
        if (count >= 3 && finalS > 0) {
            for ((i, k) in ks.withIndex()) if (!avgS[i].isNaN() && avgS[i] >= finalS * 0.5) { half = k; break }
        }
        val pass = if (finalB > 0) finalS / finalB else Double.NaN
        return EventStudy(count, thr * 100, ks, avgS, avgB, half, pass)
    }

    fun predict(s: Series): List<PredictStat> {
        val feats = listOf("Imbalance (tüm kitap)" to s.imbTotal, "Imbalance ±%0.5" to s.imb05,
            "Imbalance ±%1" to s.imb1, "Imbalance ±%2" to s.imb2)
        return PREDICT_H.map { h ->
            val y = DoubleArray(s.n) { Double.NaN }
            for (t in 0 until s.n - h) {
                val a = s.mid[t]; val b = s.mid[t + h]
                if (a > 0 && b > 0) y[t] = ln(b / a)
            }
            val fs = feats.map { (name, x) ->
                val c = Stats.corr(x, y)
                FeatureStat(name, c.r, if (c.r.isNaN()) Double.NaN else c.r * c.r)
            }
            val (r2, n) = Stats.multiR2(feats.map { it.second }, y)
            PredictStat(h, n, fs, r2)
        }
    }

    fun wallGroups(s: Series, events: List<WallEvent>): List<WallGroupStat> {
        val groups = linkedMapOf<String, MutableList<WallEvent>>()
        for (e in events) {
            val sideTr = if (e.side > 0) "Alış" else "Satış"
            val g = when {
                e.kind == WallKind.APPEAR -> "$sideTr duvarı belirdi"
                e.kind == WallKind.DISAPPEAR && e.cause == WallCause.FILLED -> "$sideTr duvarı yendi"
                e.kind == WallKind.DISAPPEAR && e.cause == WallCause.PARTIAL -> "$sideTr duvarı kısmen yendi/kayboldu"
                e.kind == WallKind.DISAPPEAR -> "$sideTr duvarı çekildi"
                else -> continue
            }
            groups.getOrPut(g) { ArrayList() }.add(e)
        }
        val order = listOf("Alış duvarı belirdi", "Satış duvarı belirdi", "Alış duvarı yendi", "Satış duvarı yendi",
            "Alış duvarı çekildi", "Satış duvarı çekildi", "Alış duvarı kısmen yendi/kayboldu", "Satış duvarı kısmen yendi/kayboldu")
        return order.mapNotNull { g ->
            val list = groups[g] ?: return@mapNotNull null
            val sums = DoubleArray(WALL_H.size); val cnts = IntArray(WALL_H.size)
            var up = 0; var upN = 0
            for (e in list) {
                val i = s.idx(e.tsMs / 1000)
                if (i < 0 || i >= s.n) continue
                val p0 = s.price[i]
                if (!(p0 > 0)) continue
                for ((hi, h) in WALL_H.withIndex()) {
                    val j = i + h
                    if (j >= s.n) continue
                    val p = s.price[j]
                    if (p > 0) {
                        val r = (p / p0 - 1) * 100
                        sums[hi] += r; cnts[hi]++
                        if (h == 60) { upN++; if (r > 0) up++ }
                    }
                }
            }
            WallGroupStat(g, list.size, DoubleArray(WALL_H.size) { if (cnts[it] > 0) sums[it] / cnts[it] else Double.NaN },
                if (upN > 0) up * 100.0 / upN else Double.NaN)
        }
    }

    fun run(s: Series, wallEvents: List<WallEvent>, name: String = "SOXLB", refName: String = "BTC"): Result {
        val coverage = if (s.n == 0) 0.0 else s.mid.count { !it.isNaN() } * 100.0 / s.n
        fun change(a: DoubleArray): Double {
            val f = a.firstOrNull { !it.isNaN() } ?: return Double.NaN
            val l = a.lastOrNull { !it.isNaN() } ?: return Double.NaN
            return (l / f - 1) * 100
        }
        val hs = HORIZONS.map { horizonStat(s, it) }
        val lag = lagProfile(s)
        val ev = eventStudy(s)
        val pr = predict(s)
        val wg = wallGroups(s, wallEvents)
        val res = Result(s.start, s.start + s.n - 1, s.n, coverage, change(s.price), change(s.btc), hs, lag, ev, pr, wg, emptyList(), name, refName)
        return Result(res.from, res.to, res.seconds, res.coverage, res.priceChangePct, res.btcChangePct,
            hs, lag, ev, pr, wg, summarize(res), name, refName)
    }

    private fun f(d: Double, digits: Int = 2): String =
        if (d.isNaN() || d.isInfinite()) "—" else String.format(java.util.Locale("tr"), "%.${digits}f", d)

    private fun strength(r: Double): String = when {
        r.isNaN() -> "hesaplanamadı"
        abs(r) >= 0.7 -> "çok güçlü"
        abs(r) >= 0.5 -> "güçlü"
        abs(r) >= 0.3 -> "orta"
        abs(r) >= 0.1 -> "zayıf"
        else -> "yok denecek kadar az"
    }

    fun summarize(r: Result): List<String> {
        val A = r.name; val B = r.refName
        val out = ArrayList<String>()
        if (r.seconds < 600) out.add("Seçilen aralık kısa (${r.seconds} sn); sonuçlar güvenilir olmayabilir.")
        out.add("Aralıkta $A %${f(r.priceChangePct)}, $B %${f(r.btcChangePct)} değişti. Emir defteri kapsaması %${f(r.coverage, 0)}.")
        val h1m = r.horizons.firstOrNull { it.h == 60 }
        val h5m = r.horizons.firstOrNull { it.h == 300 }
        val bh = if (h1m != null && h1m.n >= 10) h1m else h5m
        if (bh != null && !bh.beta.isNaN()) {
            val lbl = if (bh.h == 60) "1 dakikalık" else "5 dakikalık"
            out.add("Beta: $B %1 hareket ettiğinde $A ortalama %${f(bh.beta)} ${if (bh.beta >= 0) "aynı" else "ters"} yönde hareket etti ($lbl getirilerle, korelasyon ${f(bh.corr)} → ${strength(bh.corr)} ilişki, n=${bh.n}).")
        } else out.add("Beta hesaplamak için yeterli veri yok.")
        val h1 = r.horizons.firstOrNull { it.h == 1 }
        if (h1 != null && h1m != null && !h1.corr.isNaN() && !h1m.corr.isNaN()) {
            out.add("Saniyelik getirilerde korelasyon ${f(h1.corr)}, dakikalıkta ${f(h1m.corr)}. " +
                    if (h1m.corr > h1.corr + 0.1) "Fark büyük: $A, $B'yi anında değil gecikmeyle takip ediyor." else "Kısa ve uzun vadede benzer ilişki.")
        }
        val lag = r.lag
        if (lag.peakLag != null && !lag.peakCorr.isNaN() && lag.peakCorr > 0.05) {
            out.add(if (lag.peakLag > 0) "Gecikme: $A, $B hareketlerine en güçlü tepkiyi ~${lag.peakLag} sn sonra veriyor (korelasyon ${f(lag.peakCorr)})."
            else if (lag.peakLag == 0) "Gecikme: $A ile $B aynı saniye içinde hareket ediyor (korelasyon ${f(lag.peakCorr)})."
            else "Gecikme: $A, $B'den ~${-lag.peakLag} sn ÖNCE hareket ediyor gibi görünüyor (korelasyon ${f(lag.peakCorr)}).")
        } else out.add("Gecikme: $B ile saniye düzeyinde belirgin bir ilişki bulunamadı.")
        val ev = r.event
        if (ev.count >= 3) {
            val ht = ev.halfTime
            out.add("$B'nin ${ev.count} büyük hareketinde (10 sn'de ≥%${f(ev.thresholdPct)}) $A, $B hareketinin ortalama %${f(ev.passThrough * 100, 0)} kadarını yansıttı" +
                    (if (ht != null) "; tepkinin yarısına hareket bittikten ${if (ht >= 0) "$ht sn sonra" else "${-ht} sn önce (hareket sürerken)"} ulaştı." else "."))
        }
        val p30 = r.predict.firstOrNull { it.h == 30 }
        if (p30 != null && !p30.multiR2.isNaN()) {
            val bestF = p30.features.filter { !it.corr.isNaN() }.maxByOrNull { abs(it.corr) }
            out.add("Emir defteri: imbalance ve bantlar sonraki 30 sn fiyat değişiminin %${f(p30.multiR2 * 100, 1)} kadarını açıklıyor (R²)." +
                    (if (bestF != null) " En etkili gösterge: ${bestF.name} (korelasyon ${f(bestF.corr)}${if (bestF.corr > 0) ", alış ağırlığı fiyatı yukarı itiyor" else ""})." else ""))
        }
        for (g in r.walls) {
            if (g.n < 3) continue
            val m60 = g.meanPct[2]
            if (m60.isNaN()) continue
            out.add("${g.group} (${g.n} kez): sonraki 60 sn'de fiyat ortalama %${f(m60, 3)} değişti, %${f(g.upPct60, 0)} oranında yükseldi.")
        }
        return out
    }

    fun toJson(r: Result): JsonObject = buildJsonObject {
        put("name", r.name); put("refName", r.refName)
        putJsonObject("range") {
            put("from", r.from); put("to", r.to); put("seconds", r.seconds)
            put("coverage", Js.num(r.coverage, 1))
            put("priceChangePct", Js.num(r.priceChangePct, 4)); put("btcChangePct", Js.num(r.btcChangePct, 4))
        }
        putJsonArray("corr") {
            for ((i, h) in r.horizons.withIndex()) add(buildJsonObject {
                put("h", h.h); put("label", HORIZON_LABELS[i]); put("corr", Js.num(h.corr, 4)); put("beta", Js.num(h.beta, 4)); put("n", h.n)
            })
        }
        putJsonObject("lag") {
            put("window", r.lag.window)
            put("peakLag", r.lag.peakLag?.let { JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)
            put("peakCorr", Js.num(r.lag.peakCorr, 4))
            putJsonArray("profile") { for ((k, c) in r.lag.profile) add(buildJsonArray { add(JsonPrimitive(k)); add(Js.num(c, 4)) }) }
        }
        putJsonObject("event") {
            put("count", r.event.count); put("thresholdPct", Js.num(r.event.thresholdPct, 4))
            put("halfTime", r.event.halfTime?.let { JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)
            put("passThrough", Js.num(r.event.passThrough, 4))
            putJsonArray("k") { r.event.ks.forEach { add(JsonPrimitive(it)) } }
            put("soxl", Js.arr(r.event.soxl, 5)); put("btc", Js.arr(r.event.btc, 5))
        }
        putJsonArray("predict") {
            for (p in r.predict) add(buildJsonObject {
                put("h", p.h); put("n", p.n); put("multiR2", Js.num(p.multiR2, 5))
                putJsonArray("features") {
                    for (fs in p.features) add(buildJsonObject { put("name", fs.name); put("corr", Js.num(fs.corr, 4)); put("r2", Js.num(fs.r2, 5)) })
                }
            })
        }
        putJsonArray("walls") {
            for (g in r.walls) add(buildJsonObject {
                put("group", g.group); put("n", g.n)
                putJsonArray("h") { WALL_H.forEach { add(JsonPrimitive(it)) } }
                put("meanPct", Js.arr(g.meanPct, 4)); put("upPct60", Js.num(g.upPct60, 1))
            })
        }
        putJsonArray("summary") { r.summary.forEach { add(JsonPrimitive(it)) } }
    }
}
