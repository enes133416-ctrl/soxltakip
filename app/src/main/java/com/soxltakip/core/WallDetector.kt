package com.soxltakip.core

data class WallConfig(
    /** Seviye miktarı, banttaki seviyelerin medyan miktarının bu katı ise duvar sayılır. */
    val multiple: Double = 5.0,
    /** Ayrıca en az bu kadar USDT değerinde olmalı. */
    val minNotional: Double = 5_000.0,
    /** Duvar, eşiğin bu oranının altına inince "kayboldu" sayılır (histerezis). */
    val exitRatio: Double = 0.5,
    /** Son olaydaki miktara göre bu oranda değişim olunca "büyüdü/küçüldü" olayı. */
    val changeRatio: Double = 0.25,
    /** Takip bandı (yüzde). Bandın 2 katından uzaklaşan duvar sessizce bırakılır. */
    val bandPct: Double = 2.0,
    /** Medyan referansının üstel yumuşatma katsayısı. */
    val medianAlpha: Double = 0.1
)

/**
 * Emir duvarı olaylarını tespit eder. Her saniye bir kez çağrılır.
 * Kayboluş/küçülme nedeni: miktar düşüşü, o fiyatta o tarafı vuran işlemlerle karşılaştırılır.
 * İşlem/düşüş oranı >= 0.8 → yendi, >= 0.2 → kısmen yendi, aksi halde çekildi.
 */
class WallDetector(var cfg: WallConfig = WallConfig()) {

    private data class Key(val side: Int, val priceE8: Long)
    private class Tracked(val side: Int, val priceE8: Long, var qty: Double, var eventQty: Double) {
        var traded = 0.0
        var cancelled = 0.0
        fun resetAccum() { traded = 0.0; cancelled = 0.0 }
    }

    private val tracked = HashMap<Key, Tracked>()

    /** Yumuşatılmış medyan seviye miktarı. */
    var refQty: Double = Double.NaN
        private set

    val activeCount: Int get() = tracked.size

    fun clear() { tracked.clear() }

    fun threshold(mid: Double): Double {
        val rel = if (refQty.isNaN()) Double.POSITIVE_INFINITY else cfg.multiple * refQty
        val abs = if (mid > 0) cfg.minNotional / mid else 0.0
        return maxOf(rel, abs)
    }

    /** (taraf, fiyat, miktar) */
    fun activeWalls(): List<Triple<Int, Double, Double>> =
        tracked.values.map { Triple(it.side, Num.e8ToDouble(it.priceE8), it.qty) }

    fun update(
        tsMs: Long,
        bandBids: List<Level>,
        bandAsks: List<Level>,
        mid: Double,
        qtyAt: (side: Int, priceE8: Long) -> Double,
        tape: TradeTape
    ): List<WallEvent> {
        val events = ArrayList<WallEvent>()
        if (mid <= 0 || (bandBids.isEmpty() && bandAsks.isEmpty())) return events

        // 1) Referans medyan
        val qtys = DoubleArray(bandBids.size + bandAsks.size)
        var i = 0
        for (l in bandBids) qtys[i++] = l.qty
        for (l in bandAsks) qtys[i++] = l.qty
        qtys.sort()
        val med = if (qtys.size % 2 == 1) qtys[qtys.size / 2] else (qtys[qtys.size / 2 - 1] + qtys[qtys.size / 2]) / 2
        refQty = if (refQty.isNaN()) med else refQty + cfg.medianAlpha * (med - refQty)
        val thr = threshold(mid)
        val midE8 = mid * E8
        val maxDist = cfg.bandPct * 2 / 100.0

        // 2) Takip edilen duvarlar
        val it = tracked.values.iterator()
        while (it.hasNext()) {
            val t = it.next()
            val newQty = qtyAt(t.side, t.priceE8)
            if (kotlin.math.abs(t.priceE8 - midE8) / midE8 > maxDist) { it.remove(); continue }
            if (newQty < t.qty) {
                val dec = t.qty - newQty
                val got = tape.consume(t.side, t.priceE8, dec)
                t.traded += got
                t.cancelled += dec - got
            }
            when {
                newQty < thr * cfg.exitRatio -> {
                    events.add(WallEvent(tsMs, t.side, t.priceE8, WallKind.DISAPPEAR, newQty, t.eventQty, cause(t), t.traded, mid))
                    it.remove()
                }
                newQty >= t.eventQty * (1 + cfg.changeRatio) -> {
                    events.add(WallEvent(tsMs, t.side, t.priceE8, WallKind.GROW, newQty, t.eventQty, WallCause.NONE, 0.0, mid))
                    t.eventQty = newQty; t.resetAccum()
                }
                newQty <= t.eventQty * (1 - cfg.changeRatio) -> {
                    events.add(WallEvent(tsMs, t.side, t.priceE8, WallKind.SHRINK, newQty, t.eventQty, cause(t), t.traded, mid))
                    t.eventQty = newQty; t.resetAccum()
                }
            }
            t.qty = newQty
        }

        // 3) Yeni duvarlar
        fun scan(levels: List<Level>, side: Int) {
            for (l in levels) {
                if (l.qty < thr) continue
                if (kotlin.math.abs(l.priceE8 - midE8) / midE8 > cfg.bandPct / 100.0) continue
                val k = Key(side, l.priceE8)
                if (tracked.containsKey(k)) continue
                tracked[k] = Tracked(side, l.priceE8, l.qty, l.qty)
                events.add(WallEvent(tsMs, side, l.priceE8, WallKind.APPEAR, l.qty, 0.0, WallCause.NONE, 0.0, mid))
            }
        }
        scan(bandBids, 1)
        scan(bandAsks, -1)
        return events
    }

    private fun cause(t: Tracked): WallCause {
        val total = t.traded + t.cancelled
        if (total <= 0) return WallCause.NONE
        val r = t.traded / total
        return when {
            r >= 0.8 -> WallCause.FILLED
            r >= 0.2 -> WallCause.PARTIAL
            else -> WallCause.CANCELLED
        }
    }
}
