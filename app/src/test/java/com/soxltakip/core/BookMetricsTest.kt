package com.soxltakip.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TreeMap

class BookMetricsTest {

    private fun book(): Pair<TreeMap<Long, Double>, TreeMap<Long, Double>> {
        val bids = TreeMap<Long, Double>(Comparator.reverseOrder())
        val asks = TreeMap<Long, Double>()
        // orta fiyat 100.00 (99.99 / 100.01)
        bids[Num.parseE8("99.99")] = 10.0   // %0.01 → tüm bantlar
        bids[Num.parseE8("99.60")] = 20.0   // %0.4 → 0.5/1/2
        bids[Num.parseE8("99.20")] = 30.0   // %0.8 → 1/2
        bids[Num.parseE8("98.50")] = 40.0   // %1.5 → 2
        bids[Num.parseE8("97.00")] = 50.0   // %3 → yalnız toplam
        asks[Num.parseE8("100.01")] = 5.0
        asks[Num.parseE8("100.40")] = 15.0
        asks[Num.parseE8("100.90")] = 25.0
        asks[Num.parseE8("101.90")] = 35.0
        asks[Num.parseE8("110.00")] = 100.0
        return bids to asks
    }

    @Test
    fun bandsAndImbalance() {
        val (b, a) = book()
        val s = BookMetrics.stats(b, a)!!
        assertEquals(99.99, s.bestBid, 1e-9)
        assertEquals(100.01, s.bestAsk, 1e-9)
        assertEquals(100.0, s.mid, 1e-9)
        assertEquals(0.02, s.spread, 1e-9)
        assertEquals(30.0, s.bid05, 1e-9)
        assertEquals(60.0, s.bid1, 1e-9)
        assertEquals(100.0, s.bid2, 1e-9)
        assertEquals(150.0, s.bidTotal, 1e-9)
        assertEquals(20.0, s.ask05, 1e-9)
        assertEquals(45.0, s.ask1, 1e-9)
        assertEquals(80.0, s.ask2, 1e-9)
        assertEquals(180.0, s.askTotal, 1e-9)
        assertEquals((150.0 - 180.0) / 330.0, s.imbalance, 1e-12)
        assertEquals((30.0 - 20.0) / 50.0, BookMetrics.imbalance(s.bid05, s.ask05), 1e-12)
        assertEquals(0.0, BookMetrics.imbalance(0.0, 0.0), 0.0)
    }

    @Test
    fun emptyBookGivesNull() {
        assertEquals(null, BookMetrics.stats(TreeMap(), TreeMap()))
    }

    @Test
    fun snapshotLevels_bandButAtLeastMinLevels() {
        val (b, a) = book()
        // ±%2 bandı: alışta 4 seviye, satışta 4 seviye
        val (lb, la) = BookMetrics.levelsForSnapshot(b, a, 2.0, 1)
        assertEquals(4, lb.size); assertEquals(4, la.size)
        // en az 5 seviye istenirse bant dışı da eklenir
        val (lb2, la2) = BookMetrics.levelsForSnapshot(b, a, 2.0, 5)
        assertEquals(5, lb2.size); assertEquals(5, la2.size)
        assertTrue(lb2.zipWithNext().all { it.first.priceE8 > it.second.priceE8 })
    }

    @Test
    fun realSnapshotStats() {
        val s = Fixtures.snapshot()
        val bids = TreeMap<Long, Double>(Comparator.reverseOrder()); s.bids.forEach { bids[it.priceE8] = it.qty }
        val asks = TreeMap<Long, Double>(); s.asks.forEach { asks[it.priceE8] = it.qty }
        val st = BookMetrics.stats(bids, asks)!!
        assertTrue(st.bestBid < st.bestAsk)
        assertTrue(st.bid05 <= st.bid1 && st.bid1 <= st.bid2 && st.bid2 <= st.bidTotal)
        assertTrue(st.ask05 <= st.ask1 && st.ask1 <= st.ask2 && st.ask2 <= st.askTotal)
        assertTrue(st.imbalance in -1.0..1.0)
        val (lb, la) = BookMetrics.levelsForSnapshot(bids, asks, 2.0, 100)
        assertTrue(lb.size >= 100 && la.size >= 100)
    }

    @Test
    fun snapshotCodecRoundTrip() {
        val s = Fixtures.snapshot()
        val bids = s.bids.take(150); val asks = s.asks.take(150)
        val blob = SnapshotCodec.encode(bids, asks, 1_000_000L)
        assertTrue("blob ${blob.size} bayt", blob.size < 300 * 6)
        val d = SnapshotCodec.decode(blob)
        assertEquals(bids.map { it.priceE8 }, d.bids.map { it.priceE8 })
        assertEquals(asks.map { it.priceE8 }, d.asks.map { it.priceE8 })
        for ((x, y) in bids.zip(d.bids)) assertEquals(x.qty, y.qty, x.qty * 1e-6)
        // birimin katı olmayan fiyatlar da korunur
        val odd = listOf(Level(1_234_567, 1.0), Level(1_000_000, 2.0))
        val d2 = SnapshotCodec.decode(SnapshotCodec.encode(odd, listOf(Level(2_000_001, 3.0)), 1_000_000L))
        assertEquals(odd.map { it.priceE8 }, d2.bids.map { it.priceE8 })
        assertEquals(2_000_001L, d2.asks[0].priceE8)
    }
}
