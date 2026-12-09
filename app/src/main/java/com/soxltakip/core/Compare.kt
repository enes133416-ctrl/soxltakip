package com.soxltakip.core

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * İki sembolün (ör. SOXLB ve NVDAB) saniyelik fiyatlarını karşılaştırır:
 * korelasyon/beta, gecikme profili ve büyük hareketlere tepki; ABD borsa seansı içi ve dışı ayrı ayrı.
 */
object Compare {

    private val NY: ZoneId = ZoneId.of("America/New_York")

    class Segment(val key: String, val label: String, val seconds: Int,
                  val horizons: List<Analysis.HorizonStat>, val lag: Analysis.LagStat)

    class Result(
        val target: String, val ref: String, val from: Long, val to: Long,
        val targetChangePct: Double, val refChangePct: Double, val coverage: Double,
        val segments: List<Segment>, val event: Analysis.EventStudy, val summary: List<String>
    )

    /** Hedef fiyatı `price`, referans fiyatı `btc` alanında olan seri üretir (Analysis fonksiyonları için). */
    fun pair(from: Long, to: Long, target: Series, ref: Series): Series {
        val n = (to - from + 1).toInt().coerceAtLeast(0)
        val s = Series(from, n)
        for (i in 0 until n) {
            val ti = target.idx(from + i); val ri = ref.idx(from + i)
            if (ti in 0 until target.n) s.price[i] = target.price[ti]
            if (ri in 0 until ref.n) s.btc[i] = ref.price[ri]
        }
        return s
    }

    /**
     * ABD normal seansı (New York saatiyle hafta içi 09:30–16:00). Resmi tatiller ayrıca düşülmez.
     * Sınırlar dakika başında olduğu için dakika başına bir kez hesaplanır.
     */
    fun usSessionMask(start: Long, n: Int): BooleanArray {
        val m = BooleanArray(n)
        var i = 0
        while (i < n) {
            val t = start + i
            val z = Instant.ofEpochSecond(t).atZone(NY)
            val mins = z.hour * 60 + z.minute
            val open = z.dayOfWeek != DayOfWeek.SATURDAY && z.dayOfWeek != DayOfWeek.SUNDAY && mins >= 9 * 60 + 30 && mins < 16 * 60
            val untilNextMinute = (60 - (t % 60)).toInt()
            val end = minOf(n, i + untilNextMinute)
            if (open) for (j in i until end) m[j] = true
            i = end
        }
        return m
    }

    private fun masked(s: Series, mask: BooleanArray, keep: Boolean): Series {
        val o = Series(s.start, s.n)
        for (i in 0 until s.n) if (mask[i] == keep) { o.price[i] = s.price[i]; o.btc[i] = s.btc[i] }
        return o
    }

    private fun segment(key: String, label: String, s: Series, seconds: Int) = Segment(
        key, label, seconds,
        Analysis.HORIZONS.map { Analysis.horizonStat(s, it) },
        Analysis.lagProfile(s, minLag = -30, maxLag = 30)
    )

    fun run(s: Series, target: String, ref: String): Result {
        fun change(a: DoubleArray): Double {
            val f = a.firstOrNull { !it.isNaN() } ?: return Double.NaN
            val l = a.lastOrNull { !it.isNaN() } ?: return Double.NaN
            return (l / f - 1) * 100
        }
        val both = (0 until s.n).count { s.price[it] > 0 && s.btc[it] > 0 }
        val mask = usSessionMask(s.start, s.n)
        val inSess = mask.count { it }
        val segs = ArrayList<Segment>()
        segs.add(segment("all", "Tümü", s, s.n))
        if (inSess > 0) segs.add(segment("us", "ABD seansı", masked(s, mask, true), inSess))
        if (inSess < s.n) segs.add(segment("off", "Seans dışı", masked(s, mask, false), s.n - inSess))
        val ev = Analysis.eventStudy(s)
        val base = Result(target, ref, s.start, s.start + s.n - 1, change(s.price), change(s.btc),
            if (s.n == 0) 0.0 else both * 100.0 / s.n, segs, ev, emptyList())
        return Result(base.target, base.ref, base.from, base.to, base.targetChangePct, base.refChangePct,
            base.coverage, segs, ev, summarize(base))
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

    /** 1 dk (yetersizse 5 dk) ufkundaki istatistik. */
    fun mainHorizon(seg: Segment): Analysis.HorizonStat? {
        val h1m = seg.horizons.firstOrNull { it.h == 60 }
        val h5m = seg.horizons.firstOrNull { it.h == 300 }
        return if (h1m != null && h1m.n >= 10 && !h1m.corr.isNaN()) h1m else h5m?.takeIf { !it.corr.isNaN() }
    }

    fun leadText(a: String, b: String, lag: Analysis.LagStat): String? {
        val k = lag.peakLag ?: return null
        if (lag.peakCorr.isNaN() || lag.peakCorr <= 0.05) return null
        return when {
            k > 0 -> "$b, $a'den ~$k sn önde ($a ~$k sn sonra tepki veriyor)"
            k < 0 -> "$a, $b'den ~${-k} sn önde"
            else -> "aynı saniye içinde hareket ediyorlar"
        }
    }

    fun summarize(r: Result): List<String> {
        val a = r.target; val b = r.ref
        val out = ArrayList<String>()
        val all = r.segments.first()
        if (all.seconds < 600) out.add("Seçilen aralık kısa (${all.seconds} sn); sonuçlar güvenilir olmayabilir.")
        out.add("Aralıkta $a %${f(r.targetChangePct)}, $b %${f(r.refChangePct)} değişti. İki fiyatın birlikte bulunduğu süre %${f(r.coverage, 0)}.")
        val mh = mainHorizon(all)
        if (mh != null) {
            val lbl = if (mh.h == 60) "1 dk" else "5 dk"
            out.add("$lbl getirilerde korelasyon ${f(mh.corr)} (${strength(mh.corr)}); beta ${f(mh.beta)}: $b %1 hareket edince $a ortalama %${f(mh.beta)} ${if (mh.beta >= 0) "aynı" else "ters"} yönde hareket etti.")
        } else out.add("Korelasyon ve beta için yeterli ortak veri yok.")
        leadText(a, b, all.lag)?.let { out.add("Gecikme: $it (korelasyon ${f(all.lag.peakCorr)}).") }
        val us = r.segments.firstOrNull { it.key == "us" }
        val off = r.segments.firstOrNull { it.key == "off" }
        if (us != null && off != null) {
            val mu = mainHorizon(us); val mo = mainHorizon(off)
            if (mu != null && mo != null) {
                out.add("ABD seansında korelasyon ${f(mu.corr)}, beta ${f(mu.beta)}; seans dışında korelasyon ${f(mo.corr)}, beta ${f(mo.beta)}." +
                        if (mu.corr > mo.corr + 0.15) " Borsa açıkken ilişki belirgin şekilde daha güçlü." else if (mo.corr > mu.corr + 0.15) " Seans dışında ilişki daha güçlü." else "")
            }
        }
        if (r.event.count >= 3 && !r.event.passThrough.isNaN()) {
            out.add("$b'nin ${r.event.count} büyük hareketinde (10 sn'de ≥%${f(r.event.thresholdPct)}) $a bu hareketin ortalama %${f(r.event.passThrough * 100, 0)} kadarını yansıttı" +
                    (r.event.halfTime?.let { "; tepkinin yarısına ${if (it >= 0) "$it sn sonra" else "hareket sürerken"} ulaştı." } ?: "."))
        }
        return out
    }

    fun toJson(r: Result): JsonObject = buildJsonObject {
        put("target", r.target); put("ref", r.ref)
        put("from", r.from); put("to", r.to)
        put("targetChangePct", Js.num(r.targetChangePct, 4)); put("refChangePct", Js.num(r.refChangePct, 4))
        put("coverage", Js.num(r.coverage, 1))
        putJsonArray("segments") {
            for (sg in r.segments) add(buildJsonObject {
                put("key", sg.key); put("label", sg.label); put("seconds", sg.seconds)
                putJsonArray("corr") {
                    for ((i, h) in sg.horizons.withIndex()) add(buildJsonObject {
                        put("h", h.h); put("label", Analysis.HORIZON_LABELS[i]); put("corr", Js.num(h.corr, 4)); put("beta", Js.num(h.beta, 4)); put("n", h.n)
                    })
                }
                put("peakLag", sg.lag.peakLag?.let { JsonPrimitive(it) } ?: JsonNull)
                put("peakCorr", Js.num(sg.lag.peakCorr, 4))
                putJsonArray("profile") { for ((k, c) in sg.lag.profile) add(buildJsonArray { add(JsonPrimitive(k)); add(Js.num(c, 4)) }) }
            })
        }
        put("eventCount", r.event.count)
        put("passThrough", Js.num(r.event.passThrough, 4))
        put("halfTime", r.event.halfTime?.let { JsonPrimitive(it) } ?: JsonNull)
        putJsonArray("summary") { r.summary.forEach { add(JsonPrimitive(it)) } }
    }
}
