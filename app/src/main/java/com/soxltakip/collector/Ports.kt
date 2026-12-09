package com.soxltakip.collector

import com.soxltakip.core.AggTrade
import com.soxltakip.core.GapRow
import com.soxltakip.core.Kline
import com.soxltakip.core.SummaryRow
import com.soxltakip.core.WallConfig
import com.soxltakip.core.WallEvent

/** Toplayıcının yazdığı yer (Android'de toplu SQLite yazıcı). */
interface DataSink {
    fun summary(row: SummaryRow, replace: Boolean)
    fun snapshot(ts: Long, mid: Double, blob: ByteArray)
    fun trade(t: AggTrade, fromRest: Boolean)
    fun trades(ts: List<AggTrade>, fromRest: Boolean) { ts.forEach { trade(it, fromRest) } }
    fun wall(e: WallEvent)
    fun kline(symbol: String, k: Kline)
    fun gap(g: GapRow)
    fun log(tsMs: Long, msg: String)
}

/** Toplayıcının açılışta okuduğu bilgiler. */
interface StoreQueries {
    fun lastAggId(): Long?
    fun lastSummaryTs(): Long?
    fun lastSummaryPrices(): Pair<Double, Double>?
    fun lastKlineOpen(symbol: String): Long?
    fun countSummarySince(ts: Long): Long
    fun countGapsSince(ts: Long): Long
    fun countLogsSince(tsMs: Long, prefix: String): Long
}

data class CollectorConfig(
    val symbol: String,
    val btcSymbol: String,
    val bandPct: Double,
    val minLevels: Int,
    val wall: WallConfig,
    val initialKlineDays: Int = 30,
    val maxBackfillSec: Long = 3L * 24 * 3600,
    /**
     * true: BTC işlemleri, 1 dk mumları ve boşluk doldurma dahil tam BTC verisi (ana sembol).
     * false: yalnızca BTC'nin saniyelik fiyatı (ek semboller; BTC akışı tekrar tekrar çekilmesin).
     */
    val fullBtc: Boolean = true
)

/** Durum bilgisi (arayüz ve bildirim için). */
class CollectorState {
    @Volatile var running = false
    @Volatile var connected = false
    @Volatile var bookSynced = false
    @Volatile var wsUrl = ""
    @Volatile var restBase = ""
    @Volatile var lastMsgMs = 0L
    @Volatile var lastRecordMs = 0L
    @Volatile var recordsToday = 0L
    @Volatile var resyncsToday = 0L
    @Volatile var gapsToday = 0L
    @Volatile var wallEventsToday = 0L
    @Volatile var lastError: String? = null
    @Volatile var lastPrice = Double.NaN
    @Volatile var lastBtc = Double.NaN
    @Volatile var lastImbalance = Double.NaN
    @Volatile var timeOffsetMs = 0L
    @Volatile var backfillRunning = false
    @Volatile var dayStart = 0L
    @Volatile var startedAtMs = 0L
    @Volatile var reconnects = 0L
    @Volatile var tickSize = 0.01
}
