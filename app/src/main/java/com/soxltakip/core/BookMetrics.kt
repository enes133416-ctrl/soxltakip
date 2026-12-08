package com.soxltakip.core

import java.util.NavigableMap

data class BookStats(
    val bestBid: Double,
    val bestAsk: Double,
    val mid: Double,
    val spread: Double,
    val bidTotal: Double,
    val askTotal: Double,
    /** (bidTotal - askTotal) / (bidTotal + askTotal) — tüm yerel kitap üzerinden */
    val imbalance: Double,
    val bid05: Double, val ask05: Double,
    val bid1: Double, val ask1: Double,
    val bid2: Double, val ask2: Double
)

object BookMetrics {

    fun imbalance(bid: Double, ask: Double): Double {
        val s = bid + ask
        return if (s > 0) (bid - ask) / s else 0.0
    }

    /**
     * bids: yüksekten düşüğe, asks: düşükten yükseğe sıralı.
     * Bant hacmi: alışlarda fiyat >= mid*(1-b), satışlarda fiyat <= mid*(1+b) (b = %0.5, %1, %2).
     */
    fun stats(bids: NavigableMap<Long, Double>, asks: NavigableMap<Long, Double>): BookStats? {
        if (bids.isEmpty() || asks.isEmpty()) return null
        val bb = bids.firstKey()
        val ba = asks.firstKey()
        val midE8 = (bb + ba) / 2.0
        val mid = midE8 / E8
        val b05 = midE8 * (1 - 0.005); val b1 = midE8 * (1 - 0.01); val b2 = midE8 * (1 - 0.02)
        val a05 = midE8 * (1 + 0.005); val a1 = midE8 * (1 + 0.01); val a2 = midE8 * (1 + 0.02)
        var bidTotal = 0.0; var bid05 = 0.0; var bid1 = 0.0; var bid2 = 0.0
        for ((p, q) in bids) {
            bidTotal += q
            if (p >= b2) { bid2 += q; if (p >= b1) { bid1 += q; if (p >= b05) bid05 += q } }
        }
        var askTotal = 0.0; var ask05 = 0.0; var ask1 = 0.0; var ask2 = 0.0
        for ((p, q) in asks) {
            askTotal += q
            if (p <= a2) { ask2 += q; if (p <= a1) { ask1 += q; if (p <= a05) ask05 += q } }
        }
        return BookStats(
            bestBid = bb.toDouble() / E8, bestAsk = ba.toDouble() / E8, mid = mid,
            spread = (ba - bb).toDouble() / E8,
            bidTotal = bidTotal, askTotal = askTotal, imbalance = imbalance(bidTotal, askTotal),
            bid05 = bid05, ask05 = ask05, bid1 = bid1, ask1 = ask1, bid2 = bid2, ask2 = ask2
        )
    }

    /**
     * Kaydedilecek seviyeler: orta fiyatın ±bandPct yüzdesi içindekiler, ama her taraf için en az minLevels seviye.
     */
    fun levelsForSnapshot(
        bids: NavigableMap<Long, Double>,
        asks: NavigableMap<Long, Double>,
        bandPct: Double,
        minLevels: Int
    ): Pair<List<Level>, List<Level>> {
        if (bids.isEmpty() || asks.isEmpty()) return emptyList<Level>() to emptyList()
        val midE8 = (bids.firstKey() + asks.firstKey()) / 2.0
        val lo = midE8 * (1 - bandPct / 100.0)
        val hi = midE8 * (1 + bandPct / 100.0)
        val outB = ArrayList<Level>()
        for ((p, q) in bids) {
            if (p < lo && outB.size >= minLevels) break
            outB.add(Level(p, q))
        }
        val outA = ArrayList<Level>()
        for ((p, q) in asks) {
            if (p > hi && outA.size >= minLevels) break
            outA.add(Level(p, q))
        }
        return outB to outA
    }
}
