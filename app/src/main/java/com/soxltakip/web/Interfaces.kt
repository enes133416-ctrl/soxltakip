package com.soxltakip.web

import com.soxltakip.core.AggTrade
import com.soxltakip.core.GapRow
import com.soxltakip.core.Kline
import com.soxltakip.core.SummaryRow
import com.soxltakip.core.WallEvent
import kotlinx.coroutines.flow.SharedFlow

/** Web katmanının veri erişimi. Android'de SQLite, testte bellek içi uygulanır. */
interface DataRepository {
    fun summaryRows(from: Long, to: Long): List<SummaryRow>
    /** res saniyelik gruplar: fiyatlar ortalama, hacimler toplam. */
    fun summaryAgg(from: Long, to: Long, res: Int): List<SummaryRow>
    fun forEachSummary(from: Long, to: Long, fn: (SummaryRow) -> Unit)
    fun klines(symbol: String, fromMs: Long, toMs: Long): List<Kline>
    fun wallEvents(fromMs: Long, toMs: Long, limit: Int): List<WallEvent>
    /** Aralıktaki en büyük işlemler (miktara göre azalan). */
    fun largeTrades(fromMs: Long, toMs: Long, limit: Int): List<AggTrade>
    fun forEachTrade(fromMs: Long, toMs: Long, fn: (AggTrade) -> Unit)
    fun gaps(from: Long, to: Long): List<GapRow>
    fun forEachSnapshot(from: Long, to: Long, fn: (ts: Long, mid: Double, blob: ByteArray) -> Unit)
    /** Aralıktaki orta fiyatın min/max'ı. */
    fun midRange(from: Long, to: Long): Pair<Double, Double>?
    fun logs(limit: Int): List<Pair<Long, String>>
}

interface StatusProvider {
    /** Durum çubuğu için JSON. */
    fun statusJson(): String
    /** Her saniye yayınlanan canlı satır (JSON). */
    val live: SharedFlow<String>
    fun tickSize(): Double
    fun mainSymbol(): String
    fun btcSymbol(): String
    fun bandPct(): Double
    /** Kaydedilen tüm semboller (ilk sıradaki ana sembol). */
    fun symbols(): List<String> = listOf(mainSymbol())
    fun tickSize(symbol: String): Double = tickSize()
}

interface AuthStore {
    fun passwordHash(): String?
    fun loadSessions(): Map<String, Long>
    fun saveSessions(sessions: Map<String, Long>)
}

fun interface AssetSource {
    fun open(path: String): ByteArray?
}
