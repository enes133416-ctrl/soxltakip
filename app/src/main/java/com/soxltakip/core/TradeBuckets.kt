package com.soxltakip.core

/** Bir saniyedeki işlem özeti. */
class TradeBucket {
    var buyVol = 0.0
    var sellVol = 0.0
    var buyCnt = 0
    var sellCnt = 0
    var maxQty = 0.0
    var maxIsBuy = false
    var lastPrice = Double.NaN
    var lastId = -1L

    fun add(t: AggTrade) {
        if (t.isBuy) { buyVol += t.qty; buyCnt++ } else { sellVol += t.qty; sellCnt++ }
        if (t.qty > maxQty) { maxQty = t.qty; maxIsBuy = t.isBuy }
        if (t.id >= lastId) { lastId = t.id; lastPrice = t.price }
    }
}

/** İşlemleri Binance işlem zamanına (T) göre saniyelere ayırır. */
class SecondBuckets {
    private val map = HashMap<Long, TradeBucket>()

    fun add(t: AggTrade) {
        map.getOrPut(t.timeMs / 1000) { TradeBucket() }.add(t)
    }

    /** Saniyeyi al ve o saniye ile daha eskilerini sil. */
    fun take(sec: Long): TradeBucket? {
        val b = map.remove(sec)
        if (map.isNotEmpty()) map.keys.removeAll { it < sec }
        return b
    }

    fun clear() = map.clear()

    companion object {
        fun aggregate(trades: Iterable<AggTrade>): Map<Long, TradeBucket> {
            val m = HashMap<Long, TradeBucket>()
            for (t in trades) m.getOrPut(t.timeMs / 1000) { TradeBucket() }.add(t)
            return m
        }
    }
}

/**
 * Duvar kayboluşlarını işlemlerle eşleştirmek için son birkaç saniyenin işlemlerini
 * (taraf, fiyat) bazında tutar. Alış duvarını satış agresörleri (buyerMaker=true),
 * satış duvarını alış agresörleri yer.
 */
class TradeTape(private val windowMs: Long = 3000) {
    private class Entry(val timeMs: Long, val side: Int, val priceE8: Long, var qty: Double)
    private val entries = ArrayDeque<Entry>()

    fun add(t: AggTrade) {
        // Vurulan kitap tarafı: alıcı maker ise alış emri (bid) yenmiştir.
        val hitSide = if (t.buyerMaker) 1 else -1
        entries.addLast(Entry(t.timeMs, hitSide, t.priceE8, t.qty))
    }

    fun prune(nowMs: Long) {
        while (entries.isNotEmpty() && entries.first().timeMs < nowMs - windowMs) entries.removeFirst()
    }

    fun available(side: Int, priceE8: Long): Double {
        var s = 0.0
        for (e in entries) if (e.side == side && e.priceE8 == priceE8) s += e.qty
        return s
    }

    /** En fazla maxQty kadar işlemi "tüketir" ve tüketilen miktarı döner. */
    fun consume(side: Int, priceE8: Long, maxQty: Double): Double {
        var need = maxQty
        var got = 0.0
        for (e in entries) {
            if (need <= 0) break
            if (e.side == side && e.priceE8 == priceE8 && e.qty > 0) {
                val take = minOf(e.qty, need)
                e.qty -= take; need -= take; got += take
            }
        }
        return got
    }

    fun clear() = entries.clear()
}
