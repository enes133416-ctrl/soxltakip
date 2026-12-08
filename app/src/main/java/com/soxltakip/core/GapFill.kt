package com.soxltakip.core

/** REST'ten fromId ile aggTrade sayfası getiren kaynak (test için sahte uygulanabilir). */
fun interface AggTradeSource {
    suspend fun aggTradesFrom(fromId: Long, limit: Int): List<AggTrade>
}

/** REST'ten mum (kline) sayfası getiren kaynak. */
fun interface KlineSource {
    suspend fun klines(symbol: String, interval: String, startMs: Long, endMs: Long, limit: Int): List<Kline>
}

data class TradeFillResult(val count: Long, val firstTimeMs: Long?, val lastTimeMs: Long?, val lastId: Long?, val complete: Boolean)

object GapFill {

    /**
     * fromId'den başlayıp untilIdExclusive'e (null ise kaynakta ne varsa sonuna) kadar
     * eksik aggTrade'leri sayfa sayfa (1000'er) getirir ve sink'e verir.
     */
    suspend fun fillTrades(
        source: AggTradeSource,
        fromId: Long,
        untilIdExclusive: Long?,
        maxTrades: Long = 2_000_000,
        pageSize: Int = 1000,
        sink: suspend (List<AggTrade>) -> Unit
    ): TradeFillResult {
        var next = fromId
        var count = 0L
        var first: Long? = null
        var last: Long? = null
        var lastId: Long? = null
        while (count < maxTrades) {
            if (untilIdExclusive != null && next >= untilIdExclusive) return TradeFillResult(count, first, last, lastId, true)
            val page = source.aggTradesFrom(next, pageSize)
            if (page.isEmpty()) return TradeFillResult(count, first, last, lastId, untilIdExclusive == null)
            val use = if (untilIdExclusive != null) page.filter { it.id < untilIdExclusive } else page
            val filtered = use.filter { it.id >= next }
            if (filtered.isNotEmpty()) {
                sink(filtered)
                count += filtered.size
                if (first == null) first = filtered.first().timeMs
                last = filtered.last().timeMs
                lastId = filtered.last().id
            }
            val maxId = page.maxOf { it.id }
            if (maxId < next) return TradeFillResult(count, first, last, lastId, false) // ilerleme yok
            next = maxId + 1
            if (page.size < pageSize && untilIdExclusive == null) return TradeFillResult(count, first, last, lastId, true)
        }
        return TradeFillResult(count, first, last, lastId, false)
    }

    /** [startMs, endMs] aralığındaki mumları sayfa sayfa getirir. */
    suspend fun fetchKlines(
        source: KlineSource,
        symbol: String,
        interval: String,
        intervalMs: Long,
        startMs: Long,
        endMs: Long,
        pageSize: Int = 1000,
        maxPages: Int = 2000,
        sink: suspend (List<Kline>) -> Unit
    ): Int {
        var next = startMs
        var total = 0
        var pages = 0
        while (next <= endMs && pages < maxPages) {
            val page = source.klines(symbol, interval, next, endMs, pageSize)
            pages++
            if (page.isEmpty()) {
                // Bu aralıkta veri yok: bir sayfa ileri atla.
                next += intervalMs * pageSize
                continue
            }
            val use = page.filter { it.openTime in next..endMs }
            if (use.isNotEmpty()) { sink(use); total += use.size }
            val lastOpen = page.maxOf { it.openTime }
            if (lastOpen < next) break
            next = lastOpen + intervalMs
        }
        return total
    }

    /**
     * Boşluk aralığı için saniyelik özet satırları üretir (kitap yok → bookOk=false).
     * soxlTrades: o aralıktaki ham işlemler, soxl1s/btc1s: 1 saniyelik mumlar.
     * Fiyatlar ileri doğru taşınır (son bilinen değer).
     */
    fun buildGapSummaries(
        startSec: Long,
        endSec: Long,
        soxlTrades: List<AggTrade>,
        soxl1s: List<Kline>,
        btc1s: List<Kline>,
        startSoxlPrice: Double = Double.NaN,
        startBtcPrice: Double = Double.NaN
    ): List<SummaryRow> {
        if (endSec < startSec) return emptyList()
        val buckets = SecondBuckets.aggregate(soxlTrades.filter { it.timeMs / 1000 in startSec..endSec })
        val sK = soxl1s.associateBy { it.openTime / 1000 }
        val bK = btc1s.associateBy { it.openTime / 1000 }
        val out = ArrayList<SummaryRow>((endSec - startSec + 1).toInt())
        var lastS = startSoxlPrice
        var lastB = startBtcPrice
        for (s in startSec..endSec) {
            val tb = buckets[s]
            val sk = sK[s]
            val bk = bK[s]
            if (tb != null && !tb.lastPrice.isNaN()) lastS = tb.lastPrice else if (sk != null) lastS = sk.close
            if (bk != null) lastB = bk.close
            val hasData = tb != null || sk != null || bk != null
            if (!hasData && lastS.isNaN() && lastB.isNaN()) continue
            out.add(SummaryRow(
                ts = s, bookOk = false,
                buyVol = tb?.buyVol ?: 0.0, sellVol = tb?.sellVol ?: 0.0,
                buyCnt = tb?.buyCnt ?: 0, sellCnt = tb?.sellCnt ?: 0,
                maxTrade = tb?.maxQty ?: 0.0, maxTradeBuy = tb?.maxIsBuy ?: false,
                lastPrice = lastS, btcPrice = lastB,
                btcBuyVol = bk?.takerBuyVolume ?: 0.0,
                btcSellVol = bk?.let { it.volume - it.takerBuyVolume } ?: 0.0
            ))
        }
        return out
    }

    /** Servis yeniden başladığında kayıp aralığı: [son kayıt+1, şimdi-1]. */
    fun startupGap(lastRecordedSec: Long?, nowSec: Long, minGapSec: Long = 3): LongRange? {
        if (lastRecordedSec == null) return null
        if (nowSec - lastRecordedSec <= minGapSec) return null
        return (lastRecordedSec + 1) until nowSec
    }
}
