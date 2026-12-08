package com.soxltakip.net

import com.soxltakip.core.AggTrade
import com.soxltakip.core.AggTradeSource
import com.soxltakip.core.BinanceParser
import com.soxltakip.core.DepthSnapshot
import com.soxltakip.core.Kline
import com.soxltakip.core.KlineSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

class HttpStatusException(val code: Int, msg: String) : IOException(msg)

/**
 * Binance herkese açık REST uç noktaları (API anahtarı yok). Bir uç nokta erişilemezse
 * (ağ hatası, 403/451 bölge kısıtı) sıradaki alternatife geçer.
 */
class BinanceRest(
    private val client: OkHttpClient,
    private val bases: List<String> = DEFAULT_BASES,
    private val log: (String) -> Unit = {}
) {
    companion object {
        val DEFAULT_BASES = listOf(
            "https://api.binance.com",
            "https://api1.binance.com",
            "https://api2.binance.com",
            "https://api3.binance.com",
            "https://data-api.binance.vision"
        )
    }

    @Volatile var baseIndex = 0
        private set
    val currentBase: String get() = bases[baseIndex % bases.size]

    suspend fun get(pathAndQuery: String): String {
        var lastErr: Exception? = null
        for (attempt in 0 until bases.size + 1) {
            val base = currentBase
            try {
                return withContext(Dispatchers.IO) {
                    val req = Request.Builder().url(base + pathAndQuery).header("User-Agent", "soxltakip/1.0").build()
                    client.newCall(req).execute().use { resp ->
                        val body = resp.body?.string() ?: ""
                        if (!resp.isSuccessful) throw HttpStatusException(resp.code, "HTTP ${resp.code}: ${body.take(200)}")
                        body
                    }
                }
            } catch (e: HttpStatusException) {
                lastErr = e
                when (e.code) {
                    429, 418 -> { log("Binance hız sınırı (${e.code}), 30 sn bekleniyor"); delay(30_000) }
                    403, 451 -> { rotate("erişim reddedildi (${e.code})") }
                    in 500..599 -> { delay(2_000); rotate("sunucu hatası (${e.code})") }
                    else -> throw e
                }
            } catch (e: IOException) {
                lastErr = e
                rotate("ağ hatası: ${e.message}")
                delay(500)
            }
        }
        throw lastErr ?: IOException("REST isteği başarısız")
    }

    private fun rotate(reason: String) {
        val old = currentBase
        baseIndex = (baseIndex + 1) % bases.size
        log("REST $old → $currentBase ($reason)")
    }

    suspend fun serverTime(): Long = BinanceParser.parseServerTime(get("/api/v3/time"))

    suspend fun depth(symbol: String, limit: Int = 5000): DepthSnapshot =
        BinanceParser.parseSnapshot(get("/api/v3/depth?symbol=$symbol&limit=$limit"))

    suspend fun aggTradesFrom(symbol: String, fromId: Long, limit: Int = 1000): List<AggTrade> =
        BinanceParser.parseAggTrades(get("/api/v3/aggTrades?symbol=$symbol&fromId=$fromId&limit=$limit"))

    suspend fun latestAggTrades(symbol: String, limit: Int = 1): List<AggTrade> =
        BinanceParser.parseAggTrades(get("/api/v3/aggTrades?symbol=$symbol&limit=$limit"))

    suspend fun klines(symbol: String, interval: String, startMs: Long, endMs: Long, limit: Int = 1000): List<Kline> =
        BinanceParser.parseKlines(get("/api/v3/klines?symbol=$symbol&interval=$interval&startTime=$startMs&endTime=$endMs&limit=$limit"))

    suspend fun tickSizeE8(symbol: String): Long? =
        BinanceParser.parseTickSizeE8(get("/api/v3/exchangeInfo?symbol=$symbol"), symbol)

    fun aggTradeSource(symbol: String) = AggTradeSource { fromId, limit -> aggTradesFrom(symbol, fromId, limit) }
    val klineSource = KlineSource { s, i, st, en, l -> klines(s, i, st, en, l) }
}
