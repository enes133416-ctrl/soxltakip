package com.soxltakip.web

import com.soxltakip.core.AggTrade
import com.soxltakip.core.GapRow
import com.soxltakip.core.Kline
import com.soxltakip.core.SummaryRow
import com.soxltakip.core.Synth
import com.soxltakip.core.WallEvent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.CopyOnWriteArrayList

/** Bellek içi depo: Synth üretecinden beslenir (testler ve masaüstü geliştirme sunucusu için). */
class MemRepo : DataRepository {
    val rows = ConcurrentSkipListMap<Long, SummaryRow>()
    val snaps = ConcurrentSkipListMap<Long, Pair<Double, ByteArray>>()
    val walls = CopyOnWriteArrayList<WallEvent>()
    val trades = ConcurrentSkipListMap<Long, AggTrade>()
    val gapsList = CopyOnWriteArrayList<GapRow>()
    val klinesMap = HashMap<String, MutableList<Kline>>()

    fun add(s: Synth.Second) {
        rows[s.row.ts] = s.row
        snaps[s.row.ts] = s.row.mid to s.blob
        walls.addAll(s.walls)
        s.trades.forEach { trades[it.id] = it }
    }

    override fun summaryRows(from: Long, to: Long) = rows.subMap(from, true, to, true).values.toList()

    override fun summaryAgg(from: Long, to: Long, res: Int): List<SummaryRow> =
        summaryRows(from, to).groupBy { it.ts / res * res }.map { (t, g) ->
            fun avg(f: (SummaryRow) -> Double) = g.map(f).filter { !it.isNaN() }.let { if (it.isEmpty()) Double.NaN else it.average() }
            SummaryRow(t, g.any { it.bookOk }, avg { it.bestBid }, avg { it.bestAsk }, avg { it.mid }, avg { it.spread },
                avg { it.bidTotal }, avg { it.askTotal }, avg { it.imbalance }, avg { it.bid05 }, avg { it.ask05 },
                avg { it.bid1 }, avg { it.ask1 }, avg { it.bid2 }, avg { it.ask2 }, g.sumOf { it.buyVol }, g.sumOf { it.sellVol },
                g.sumOf { it.buyCnt }, g.sumOf { it.sellCnt }, g.maxOf { it.maxTrade }, false, avg { it.lastPrice }, avg { it.btcPrice },
                g.sumOf { it.btcBuyVol }, g.sumOf { it.btcSellVol })
        }

    override fun forEachSummary(from: Long, to: Long, fn: (SummaryRow) -> Unit) = summaryRows(from, to).forEach(fn)
    override fun klines(symbol: String, fromMs: Long, toMs: Long) = klinesMap[symbol].orEmpty().filter { it.openTime in fromMs..toMs }
    override fun wallEvents(fromMs: Long, toMs: Long, limit: Int) = walls.filter { it.tsMs in fromMs..toMs }.sortedByDescending { it.tsMs }.take(limit)
    override fun largeTrades(fromMs: Long, toMs: Long, limit: Int) = trades.values.filter { it.timeMs in fromMs..toMs }.sortedByDescending { it.qty }.take(limit)
    override fun forEachTrade(fromMs: Long, toMs: Long, fn: (AggTrade) -> Unit) = trades.values.filter { it.timeMs in fromMs..toMs }.forEach(fn)
    override fun gaps(from: Long, to: Long) = gapsList.filter { it.endTs >= from && it.startTs <= to }
    override fun forEachSnapshot(from: Long, to: Long, fn: (Long, Double, ByteArray) -> Unit) =
        snaps.subMap(from, true, to, true).forEach { (t, v) -> fn(t, v.first, v.second) }
    override fun midRange(from: Long, to: Long): Pair<Double, Double>? {
        val m = summaryRows(from, to).filter { it.bookOk }.map { it.mid }
        return if (m.isEmpty()) null else m.min() to m.max()
    }
    override fun logs(limit: Int) = listOf(System.currentTimeMillis() to "Toplayıcı başladı (deneme)")
}

class FakeStatus(
    val flow: MutableSharedFlow<String> = MutableSharedFlow(replay = 1, extraBufferCapacity = 64),
    val syms: List<String> = listOf("SOXLBUSDT"),
    /** Durum JSON'unun sonuna eklenecek alanlar (ör. ,"markets":[…]). */
    val extraJson: () -> String = { "" }
) : StatusProvider {
    override fun symbols() = syms
    override fun statusJson() = """{"connected":true,"bookSynced":true,"lastDataAgeSec":0,"lastRecordAgeSec":0,"recordsToday":7200,"resyncsToday":1,"gapsToday":1,"wallEventsToday":12,"backfill":false,"lastError":null,"webError":null,"ws":"wss://stream.binance.com:9443","rest":"https://api.binance.com","symbol":"SOXLBUSDT","btcSymbol":"BTCUSDT","price":35.705,"btc":47631.2,"imbalance":0.12,"queue":0,"uptimeSec":100,"disk":{"usedPct":31.2,"freeGb":176.4,"dbMb":120.5,"archiveMb":0},"battery":{"level":87,"charging":true},"now":${System.currentTimeMillis()}${extraJson()}}"""
    override val live: SharedFlow<String> get() = flow
    override fun tickSize() = 0.01
    override fun mainSymbol() = "SOXLBUSDT"
    override fun btcSymbol() = "BTCUSDT"
    override fun bandPct() = 2.0
}

class MemAuthStore(var hash: String? = PasswordHasher.hash("deneme123")) : AuthStore {
    var sessions: Map<String, Long> = emptyMap()
    override fun passwordHash() = hash
    override fun loadSessions() = sessions
    override fun saveSessions(sessions: Map<String, Long>) { this.sessions = sessions }
}
