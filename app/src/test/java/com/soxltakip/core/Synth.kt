package com.soxltakip.core

import java.util.Random
import java.util.TreeMap
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToLong

/**
 * Test ve geliştirme için sentetik piyasa:
 *  - BTC rastgele yürüyüş (+ ara sıra sıçramalar)
 *  - SOXLB = beta × BTC getirisi, [lag] saniye gecikmeyle + kendi gürültüsü
 *  - Emir defteri dengesizliği (AR süreci) sonraki fiyata küçük bir sürüklenme ekler
 *  - Kalıcı emir duvarları belirip kaybolur (yarısı işlemle yenir, yarısı iptal)
 * Gerçek LocalOrderBook/BookMetrics/WallDetector kodundan geçirilerek satırlar üretilir.
 */
class Synth(
    val startTs: Long,
    val beta: Double = 1.5,
    val lag: Int = 3,
    seed: Long = 42,
    val imbDrift: Double = 0.00008,
    /** Verilirse BTC bu kaynaktan üretilir: aynı tohumlu birden çok Synth aynı BTC yolunu paylaşır. */
    btcSeed: Long? = null,
    val v0: Double = 35.7
) {
    class Second(val row: SummaryRow, val blob: ByteArray, val walls: List<WallEvent>, val trades: List<AggTrade>)

    private val rnd = Random(seed)
    private val btcRnd = if (btcSeed != null) Random(btcSeed) else rnd
    private val tickE8 = 1_000_000L
    var ts = startTs
        private set
    private val btcHist = ArrayList<Double>()
    private var btc = 47_600.0
    private var own = 0.0
    private var imb = 0.0
    private val btc0 = btc
    private val walls = HashMap<Long, Double>() // fiyatE8 (alış +, satış -) → miktar
    private val detector = WallDetector(WallConfig(multiple = 5.0, minNotional = 2000.0))
    private val tape = TradeTape(windowMs = 3000)
    private var aggId = 1_000_000L

    fun step(): Second {
        // BTC
        var r = btcRnd.nextGaussian() * 0.00025
        if (btcRnd.nextDouble() < 0.004) r += (if (btcRnd.nextBoolean()) 1 else -1) * 0.0025
        btc *= exp(r)
        btcHist.add(btc)
        val lagged = btcHist[maxOf(0, btcHist.size - 1 - lag)]
        // dengesizlik süreci ve SOXLB'nin kendi hareketi
        imb = 0.97 * imb + rnd.nextGaussian() * 0.06
        imb = imb.coerceIn(-0.9, 0.9)
        own += rnd.nextGaussian() * 0.00012 + imbDrift * imb
        val value = v0 * exp(beta * ln(lagged / btc0) + own)
        val midTicks = (value * E8 / tickE8).roundToLong()
        val bestBid = midTicks * tickE8
        val bestAsk = bestBid + tickE8

        // duvar yaşam döngüsü
        val trades = ArrayList<AggTrade>()
        val sec = ts
        if (rnd.nextDouble() < 0.02 && walls.size < 6) {
            val side = if (rnd.nextBoolean()) 1 else -1
            val dist = 3 + rnd.nextInt(40)
            val p = if (side > 0) bestBid - dist * tickE8 else bestAsk + dist * tickE8
            walls[if (side > 0) p else -p] = 8000.0 + rnd.nextDouble() * 6000
        }
        val it = walls.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val side = if (e.key > 0) 1 else -1
            val p = kotlin.math.abs(e.key)
            val crossed = (side > 0 && p >= bestAsk) || (side < 0 && p <= bestBid)
            if (crossed || rnd.nextDouble() < 0.01) {
                if (crossed || rnd.nextBoolean()) {
                    // işlemle yenildi
                    trades.add(AggTrade(aggId++, p, e.value, sec * 1000 + 500, buyerMaker = side > 0))
                }
                it.remove()
            }
        }

        // emir defteri
        val bids = TreeMap<Long, Double>(Comparator.reverseOrder())
        val asks = TreeMap<Long, Double>()
        for (k in 0 until 160) {
            val pb = bestBid - k * tickE8
            val pa = bestAsk + k * tickE8
            bids[pb] = levelQty(pb) * (1 + imb)
            asks[pa] = levelQty(pa) * (1 - imb)
        }
        for ((key, q) in walls) {
            if (key > 0 && bids.containsKey(key)) bids[key] = bids[key]!! + q
            if (key < 0 && asks.containsKey(-key)) asks[-key] = asks[-key]!! + q
        }

        // normal işlemler
        val n = rnd.nextInt(4)
        repeat(n) {
            val buy = rnd.nextDouble() < 0.5 + imb * 0.3
            val q = 1 + rnd.nextDouble() * 60
            trades.add(AggTrade(aggId++, if (buy) bestAsk else bestBid, q, sec * 1000 + rnd.nextInt(1000), buyerMaker = !buy))
        }
        trades.sortBy { it.timeMs }
        for (t in trades) tape.add(t)
        tape.prune(sec * 1000 + 999)
        val tb = SecondBuckets.aggregate(trades)[sec]

        val st = BookMetrics.stats(bids, asks)!!
        val (lb, la) = BookMetrics.levelsForSnapshot(bids, asks, 2.0, 100)
        val evs = detector.update(sec * 1000, lb, la, st.mid, { s, p -> (if (s > 0) bids[p] else asks[p]) ?: 0.0 }, tape)
        val row = SummaryRow(
            ts = sec, bookOk = true, bestBid = st.bestBid, bestAsk = st.bestAsk, mid = st.mid, spread = st.spread,
            bidTotal = st.bidTotal, askTotal = st.askTotal, imbalance = st.imbalance,
            bid05 = st.bid05, ask05 = st.ask05, bid1 = st.bid1, ask1 = st.ask1, bid2 = st.bid2, ask2 = st.ask2,
            buyVol = tb?.buyVol ?: 0.0, sellVol = tb?.sellVol ?: 0.0, buyCnt = tb?.buyCnt ?: 0, sellCnt = tb?.sellCnt ?: 0,
            maxTrade = tb?.maxQty ?: 0.0, maxTradeBuy = tb?.maxIsBuy ?: false,
            lastPrice = tb?.lastPrice ?: st.mid, btcPrice = btc,
            btcBuyVol = rnd.nextDouble() * 2, btcSellVol = rnd.nextDouble() * 2
        )
        ts++
        return Second(row, SnapshotCodec.encode(lb, la, tickE8), evs, trades)
    }

    private fun levelQty(pE8: Long): Double {
        // fiyata bağlı sabit taban + küçük gürültü
        val h = (pE8 / tickE8 * 2654435761L) and 0xFFFF
        return (300 + h % 900) * (0.9 + rnd.nextDouble() * 0.2)
    }
}
