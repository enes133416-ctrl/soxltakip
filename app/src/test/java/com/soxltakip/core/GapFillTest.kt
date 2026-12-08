package com.soxltakip.core

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GapFillTest {

    /** Kayıtlı iki REST sayfasından (2000 gerçek aggTrade) sahte kaynak. */
    private val recorded: List<AggTrade> =
        (BinanceParser.parseAggTrades(Fixtures.text("aggtrades_p1.json")) +
                BinanceParser.parseAggTrades(Fixtures.text("aggtrades_p2.json"))).sortedBy { it.id }

    private class FakeSource(val all: List<AggTrade>) : AggTradeSource {
        var calls = 0
        override suspend fun aggTradesFrom(fromId: Long, limit: Int): List<AggTrade> {
            calls++
            return all.filter { it.id >= fromId }.take(limit)
        }
    }

    @Test
    fun fillsExactlyTheMissingIds() = runTest {
        val first = recorded.first().id
        val src = FakeSource(recorded)
        val got = ArrayList<AggTrade>()
        // Son kayıtlı id = first+99, WebSocket ilk işlem id'si = first+1500
        val res = GapFill.fillTrades(src, first + 100, first + 1500, pageSize = 300) { got.addAll(it) }
        assertTrue(res.complete)
        assertEquals(1400, res.count)
        assertEquals((first + 100 until first + 1500).toList(), got.map { it.id })
        assertEquals(got.last().id, res.lastId)
        assertEquals(5, src.calls)
    }

    @Test
    fun fillsToEndWhenUntilUnknown() = runTest {
        val src = FakeSource(recorded)
        val got = ArrayList<AggTrade>()
        val res = GapFill.fillTrades(src, recorded[1500].id, null) { got.addAll(it) }
        assertTrue(res.complete)
        assertEquals(recorded.size - 1500, got.size)
        assertEquals(got.size, got.map { it.id }.toSet().size)
    }

    @Test
    fun respectsMaxTrades_andStopsOnNoProgress() = runTest {
        val src = FakeSource(recorded)
        val res = GapFill.fillTrades(src, recorded.first().id, null, maxTrades = 500, pageSize = 250) {}
        assertFalse(res.complete)
        assertEquals(500, res.count)
        val stuck = AggTradeSource { _, _ -> listOf(recorded.first()) }
        val r2 = GapFill.fillTrades(stuck, recorded.first().id + 10, null) {}
        assertFalse(r2.complete)
        assertEquals(0, r2.count)
    }

    @Test
    fun klinePaging() = runTest {
        val ks = BinanceParser.parseKlines(Fixtures.text("klines_soxl_1m.json"))
        assertEquals(500, ks.size)
        val src = KlineSource { _, _, st, en, limit -> ks.filter { it.openTime in st..en }.take(limit) }
        val got = ArrayList<Kline>()
        val n = GapFill.fetchKlines(src, "X", "1m", 60_000, ks.first().openTime, ks.last().openTime, pageSize = 120) { got.addAll(it) }
        assertEquals(500, n)
        assertEquals(ks.map { it.openTime }, got.map { it.openTime })
    }

    @Test
    fun gapSummariesFromTradesAndKlines() {
        val sec0 = recorded.first().timeMs / 1000
        val sec1 = recorded[300].timeMs / 1000
        val trades = recorded.filter { it.timeMs / 1000 in sec0..sec1 }
        val btc = (sec0..sec1).map { s ->
            Kline(s * 1000, 1.0, 1.0, 1.0, 47_000.0 + (s - sec0), 2.0, 0.0, 3, 1.5)
        }
        val rows = GapFill.buildGapSummaries(sec0, sec1, trades, emptyList(), btc)
        assertEquals((sec1 - sec0 + 1).toInt(), rows.size)
        assertTrue(rows.all { !it.bookOk && it.mid.isNaN() })
        val totBuy = trades.filter { it.isBuy }.sumOf { it.qty }
        val totSell = trades.filter { !it.isBuy }.sumOf { it.qty }
        assertEquals(totBuy, rows.sumOf { it.buyVol }, 1e-6)
        assertEquals(totSell, rows.sumOf { it.sellVol }, 1e-6)
        assertEquals(trades.size, rows.sumOf { it.buyCnt + it.sellCnt })
        assertEquals(47_000.0 + (sec1 - sec0), rows.last().btcPrice, 1e-9)
        assertEquals(0.5, rows.first().btcSellVol, 1e-9)
        // fiyat ileri taşınır: işlem olmayan saniyede son fiyat korunur
        assertTrue(rows.all { !it.lastPrice.isNaN() })
        assertEquals(trades.last().price, rows.last().lastPrice, 1e-9)
    }

    @Test
    fun startupGapDetection() {
        assertNull(GapFill.startupGap(null, 1000))
        assertNull(GapFill.startupGap(998, 1000))
        assertEquals(901L until 1000L, GapFill.startupGap(900, 1000))
    }

    @Test
    fun secondBucketsSplitBuySell() {
        val b = SecondBuckets()
        recorded.take(200).forEach { b.add(it) }
        val sec = recorded.first().timeMs / 1000
        val agg = SecondBuckets.aggregate(recorded.take(200))[sec]!!
        val taken = b.take(sec)!!
        assertEquals(agg.buyVol, taken.buyVol, 1e-9)
        assertEquals(agg.sellCnt, taken.sellCnt)
        assertNull(b.take(sec))
    }
}
