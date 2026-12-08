package com.soxltakip.core

import com.soxltakip.core.LocalOrderBook.SnapshotResult
import com.soxltakip.core.LocalOrderBook.UpdateResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderBookSyncTest {

    private fun lv(p: String, q: Double) = Level(Num.parseE8(p), q)
    private fun ev(U: Long, u: Long, bids: List<Level> = emptyList(), asks: List<Level> = emptyList()) =
        DepthUpdate(0, U, u, bids, asks)

    @Test
    fun parseE8_exact() {
        assertEquals(3571000000L, Num.parseE8("35.71000000"))
        assertEquals(1L, Num.parseE8("0.00000001"))
        assertEquals(4763184000000L, Num.parseE8("47631.84"))
        assertEquals(500000000L, Num.parseE8("5"))
    }

    /** Gerçek kayıt: ~3 sn sonra alınan snapshot + diff akışı, hiç sıra hatası olmadan uygulanmalı. */
    @Test
    fun recordedStream_syncsAndStaysInOrder() {
        val events = Fixtures.depthEvents()
        val snap = Fixtures.snapshot()
        assertTrue(events.size > 100)
        val book = LocalOrderBook()
        // Snapshot alınmadan önce akıştan gelenler tamponlanır
        val before = events.takeWhile { it.firstId <= snap.lastUpdateId }
        for (e in before) assertEquals(UpdateResult.BUFFERED, book.onUpdate(e))
        assertEquals(SnapshotResult.OK, book.applySnapshot(snap))
        assertTrue(book.isSynced)
        var applied = 0
        for (e in events.drop(before.size)) {
            val r = book.onUpdate(e)
            assertTrue("beklenmeyen $r", r == UpdateResult.APPLIED || r == UpdateResult.IGNORED_OLD)
            if (r == UpdateResult.APPLIED) applied++
        }
        assertTrue(applied > 50)
        assertEquals(events.last().lastId, book.lastUpdateId)
        assertTrue(book.isConsistent())
        assertEquals(0, book.outOfSyncCount)
        assertNull(book.lastError)
    }

    @Test
    fun snapshotOlderThanFirstBufferedEvent_isRejected() {
        val book = LocalOrderBook()
        book.onUpdate(ev(101, 105))
        val res = book.applySnapshot(DepthSnapshot(100, listOf(lv("1", 1.0)), listOf(lv("2", 1.0))))
        assertEquals(SnapshotResult.SNAPSHOT_TOO_OLD, res)
        assertFalse(book.isSynced)
        // Daha yeni snapshot kabul edilir ve tampon doğru uygulanır
        book.onUpdate(ev(106, 110, bids = listOf(lv("1", 5.0))))
        assertEquals(SnapshotResult.OK, book.applySnapshot(DepthSnapshot(107, listOf(lv("1", 1.0)), listOf(lv("2", 1.0)))))
        assertEquals(110, book.lastUpdateId)
        assertEquals(5.0, book.qtyAt(1, Num.parseE8("1")), 0.0)
    }

    @Test
    fun bufferedEventsOlderThanSnapshot_areDropped() {
        val book = LocalOrderBook()
        book.onUpdate(ev(90, 95, bids = listOf(lv("1", 99.0))))   // u <= 100 → atılır
        book.onUpdate(ev(96, 100, bids = listOf(lv("1", 98.0))))  // u <= 100 → atılır
        book.onUpdate(ev(101, 103, asks = listOf(lv("2", 7.0))))
        assertEquals(SnapshotResult.OK, book.applySnapshot(DepthSnapshot(100, listOf(lv("1", 1.0)), listOf(lv("2", 1.0)))))
        assertEquals(1.0, book.qtyAt(1, Num.parseE8("1")), 0.0)
        assertEquals(7.0, book.qtyAt(-1, Num.parseE8("2")), 0.0)
        assertEquals(103, book.lastUpdateId)
    }

    @Test
    fun firstEventMustStraddleSnapshot() {
        val book = LocalOrderBook()
        book.onUpdate(ev(90, 95))
        // Snapshot 100; 96..100 arası olay kaçmış, sonraki olay 105'ten başlıyor → senkron yok
        book.onUpdate(ev(105, 108))
        val res = book.applySnapshot(DepthSnapshot(100, listOf(lv("1", 1.0)), listOf(lv("2", 1.0))))
        assertEquals(SnapshotResult.OUT_OF_SYNC, res)
        assertFalse(book.isSynced)
        assertEquals(1, book.bufferedCount)
        assertEquals(105L, book.firstBufferedU)
    }

    @Test
    fun gapInStream_triggersResync_andRecovers() {
        val events = Fixtures.depthEvents()
        val snap = Fixtures.snapshot()
        val book = LocalOrderBook()
        val before = events.takeWhile { it.firstId <= snap.lastUpdateId }
        before.forEach { book.onUpdate(it) }
        assertEquals(SnapshotResult.OK, book.applySnapshot(snap))
        val rest = events.drop(before.size)
        val skipAt = rest.size / 2
        var outOfSync = 0
        for ((i, e) in rest.withIndex()) {
            if (i == skipAt) continue // bir olay kayboldu
            if (book.onUpdate(e) == UpdateResult.OUT_OF_SYNC) {
                outOfSync++
                assertFalse(book.isSynced)
                assertTrue(book.lastError!!.contains("Sıra bozuldu"))
                // Resmi kural: snapshot.lastUpdateId, tampondaki ilk U'dan küçükse reddedilir
                val stale = DepthSnapshot(e.firstId - 2, listOf(lv("35.00", 10.0)), listOf(lv("36.00", 10.0)))
                assertEquals(SnapshotResult.SNAPSHOT_TOO_OLD, book.applySnapshot(stale))
                // Taze snapshot (lastUpdateId tampondaki ilk olayın [U;u] aralığında) kabul edilir
                val fresh = DepthSnapshot(e.firstId, listOf(lv("35.00", 10.0)), listOf(lv("36.00", 10.0)))
                assertEquals(SnapshotResult.OK, book.applySnapshot(fresh))
                assertTrue(book.isSynced)
            }
        }
        assertEquals(1, outOfSync)
        assertEquals(1, book.outOfSyncCount)
        assertEquals(rest.last().lastId, book.lastUpdateId)
    }

    @Test
    fun zeroQuantityRemovesLevel_andOldEventsIgnored() {
        val book = LocalOrderBook()
        book.applySnapshot(DepthSnapshot(10, listOf(lv("1.00", 3.0), lv("0.99", 2.0)), listOf(lv("1.01", 4.0))))
        assertEquals(UpdateResult.APPLIED, book.onUpdate(ev(11, 11, bids = listOf(lv("1.00", 0.0)))))
        assertEquals(Num.parseE8("0.99"), book.bestBid())
        assertEquals(UpdateResult.IGNORED_OLD, book.onUpdate(ev(9, 11, bids = listOf(lv("1.00", 50.0)))))
        assertEquals(Num.parseE8("0.99"), book.bestBid())
        assertEquals(UpdateResult.OUT_OF_SYNC, book.onUpdate(ev(13, 14)))
    }

    @Test
    fun resetClearsEverything() {
        val book = LocalOrderBook()
        book.applySnapshot(DepthSnapshot(10, listOf(lv("1", 1.0)), listOf(lv("2", 1.0))))
        book.reset()
        assertFalse(book.isSynced)
        assertTrue(book.bids.isEmpty())
        assertEquals(UpdateResult.BUFFERED, book.onUpdate(ev(500, 501)))
    }
}
