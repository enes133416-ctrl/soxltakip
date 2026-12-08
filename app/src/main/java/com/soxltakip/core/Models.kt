package com.soxltakip.core

/** Fiyatlar kayan nokta hatası olmadan 1e8 ile ölçeklenmiş Long olarak tutulur. */
const val E8 = 100_000_000L

object Num {
    /** "35.71000000" → 3571000000. Ondalık hanesi 8'den fazla ise kırpılır. */
    fun parseE8(s: String): Long {
        var i = 0
        var neg = false
        if (s.isNotEmpty() && s[0] == '-') { neg = true; i = 1 }
        var intPart = 0L
        while (i < s.length && s[i] != '.') {
            val c = s[i]
            require(c in '0'..'9') { "Geçersiz sayı: $s" }
            intPart = intPart * 10 + (c - '0')
            i++
        }
        var frac = 0L
        var digits = 0
        if (i < s.length && s[i] == '.') {
            i++
            while (i < s.length && digits < 8) {
                val c = s[i]
                require(c in '0'..'9') { "Geçersiz sayı: $s" }
                frac = frac * 10 + (c - '0')
                digits++
                i++
            }
        }
        while (digits < 8) { frac *= 10; digits++ }
        val v = intPart * E8 + frac
        return if (neg) -v else v
    }

    fun e8ToDouble(v: Long): Double = v.toDouble() / E8
}

data class Level(val priceE8: Long, val qty: Double) {
    val price: Double get() = Num.e8ToDouble(priceE8)
}

/** Binance depthUpdate olayı: U = firstId, u = lastId. */
data class DepthUpdate(
    val eventTime: Long,
    val firstId: Long,
    val lastId: Long,
    val bids: List<Level>,
    val asks: List<Level>
)

data class DepthSnapshot(val lastUpdateId: Long, val bids: List<Level>, val asks: List<Level>)

/** m = buyerMaker: true ise satıcı agresif (satış işlemi). */
data class AggTrade(
    val id: Long,
    val priceE8: Long,
    val qty: Double,
    val timeMs: Long,
    val buyerMaker: Boolean
) {
    val price: Double get() = Num.e8ToDouble(priceE8)
    val isBuy: Boolean get() = !buyerMaker
}

data class Kline(
    val openTime: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val quoteVolume: Double,
    val trades: Long,
    val takerBuyVolume: Double,
    val closed: Boolean = true
)

/** Saniyelik kayıt satırı (book_summary tablosu). Kitap yoksa ilgili alanlar NaN. */
data class SummaryRow(
    val ts: Long,
    val bookOk: Boolean,
    val bestBid: Double = Double.NaN,
    val bestAsk: Double = Double.NaN,
    val mid: Double = Double.NaN,
    val spread: Double = Double.NaN,
    val bidTotal: Double = Double.NaN,
    val askTotal: Double = Double.NaN,
    val imbalance: Double = Double.NaN,
    val bid05: Double = Double.NaN,
    val ask05: Double = Double.NaN,
    val bid1: Double = Double.NaN,
    val ask1: Double = Double.NaN,
    val bid2: Double = Double.NaN,
    val ask2: Double = Double.NaN,
    val buyVol: Double = 0.0,
    val sellVol: Double = 0.0,
    val buyCnt: Int = 0,
    val sellCnt: Int = 0,
    val maxTrade: Double = 0.0,
    val maxTradeBuy: Boolean = false,
    val lastPrice: Double = Double.NaN,
    val btcPrice: Double = Double.NaN,
    val btcBuyVol: Double = 0.0,
    val btcSellVol: Double = 0.0
)

enum class WallKind(val tr: String) {
    APPEAR("belirdi"), GROW("büyüdü"), SHRINK("küçüldü"), DISAPPEAR("kayboldu")
}

enum class WallCause(val tr: String) {
    NONE(""), FILLED("yendi"), PARTIAL("kısmen yendi"), CANCELLED("çekildi")
}

data class WallEvent(
    val tsMs: Long,
    /** 1 = alış (bid), -1 = satış (ask) */
    val side: Int,
    val priceE8: Long,
    val kind: WallKind,
    val qty: Double,
    val prevQty: Double,
    val cause: WallCause,
    val tradedQty: Double,
    val mid: Double
) {
    val price: Double get() = Num.e8ToDouble(priceE8)
    val notional: Double get() = maxOf(qty, prevQty) * price
    val distPct: Double get() = if (mid > 0) (price - mid) / mid * 100.0 else Double.NaN
}

data class GapRow(
    val startTs: Long,
    val endTs: Long,
    /** "kitap" (emir defteri yok), "baglanti" (bağlantı yok), "servis" (servis kapalı) */
    val kind: String,
    val reason: String,
    val filledTrades: Long = 0
)
