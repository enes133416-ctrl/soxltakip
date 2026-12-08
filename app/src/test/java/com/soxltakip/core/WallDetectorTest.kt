package com.soxltakip.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TreeMap

class WallDetectorTest {
    private val tick = 1_000_000L
    private val mid = 35.705
    private val bestBid = Num.parseE8("35.70")
    private val bestAsk = Num.parseE8("35.71")

    private class Book {
        val bids = TreeMap<Long, Double>(Comparator.reverseOrder())
        val asks = TreeMap<Long, Double>()
        fun qty(side: Int, p: Long) = (if (side > 0) bids[p] else asks[p]) ?: 0.0
    }

    private fun base(): Book {
        val b = Book()
        for (k in 0 until 50) {
            b.bids[bestBid - k * tick] = 100.0
            b.asks[bestAsk + k * tick] = 100.0
        }
        return b
    }

    private fun run(d: WallDetector, b: Book, sec: Long, tape: TradeTape): List<WallEvent> =
        d.update(sec * 1000, b.bids.map { Level(it.key, it.value) }, b.asks.map { Level(it.key, it.value) }, mid, b::qty, tape)

    private val cfg = WallConfig(multiple = 5.0, minNotional = 1000.0, changeRatio = 0.25, exitRatio = 0.5, medianAlpha = 1.0)

    @Test
    fun appearGrowShrinkFilledAndCancelled() {
        val d = WallDetector(cfg)
        val tape = TradeTape()
        val b = base()
        assertTrue(run(d, b, 1, tape).isEmpty())

        val wallP = bestBid - 5 * tick
        b.bids[wallP] = 1000.0
        val e1 = run(d, b, 2, tape)
        assertEquals(1, e1.size)
        assertEquals(WallKind.APPEAR, e1[0].kind)
        assertEquals(1, e1[0].side)
        assertEquals(wallP, e1[0].priceE8)

        b.bids[wallP] = 1400.0
        val e2 = run(d, b, 3, tape)
        assertEquals(WallKind.GROW, e2.single().kind)
        assertEquals(1000.0, e2.single().prevQty, 0.0)

        // 1400 → 900: 500 düşüş, tamamı o fiyatta satış işlemi (alış duvarını vuran) → küçüldü, yendi
        tape.add(AggTrade(1, wallP, 500.0, 3_900, buyerMaker = true))
        b.bids[wallP] = 900.0
        val e3 = run(d, b, 4, tape)
        assertEquals(WallKind.SHRINK, e3.single().kind)
        assertEquals(WallCause.FILLED, e3.single().cause)
        assertEquals(500.0, e3.single().tradedQty, 1e-9)

        // Tamamen kayboldu, hiç işlem yok → çekildi
        b.bids.remove(wallP)
        val e4 = run(d, b, 5, tape)
        assertEquals(WallKind.DISAPPEAR, e4.single().kind)
        assertEquals(WallCause.CANCELLED, e4.single().cause)
        assertEquals(0, d.activeCount)
    }

    @Test
    fun askWallEatenByBuys_isFilled_andTradesNotDoubleCounted() {
        val d = WallDetector(cfg)
        val tape = TradeTape()
        val b = base()
        val p = bestAsk + 3 * tick
        b.asks[p] = 2000.0
        assertEquals(WallKind.APPEAR, run(d, b, 1, tape).single().kind)
        // Satış duvarı alış agresörleriyle yenir (buyerMaker=false)
        tape.add(AggTrade(10, p, 1200.0, 1_500, buyerMaker = false))
        tape.add(AggTrade(11, p, 700.0, 1_600, buyerMaker = false))
        // yanlış taraftaki işlem sayılmamalı
        tape.add(AggTrade(12, p, 5000.0, 1_700, buyerMaker = true))
        b.asks.remove(p)
        val e = run(d, b, 2, tape).single()
        assertEquals(WallKind.DISAPPEAR, e.kind)
        assertEquals(WallCause.FILLED, e.cause)
        assertEquals(1900.0, e.tradedQty, 1e-9)
        assertEquals(0.0, tape.available(-1, p), 1e-9)
    }

    @Test
    fun partialFill() {
        val d = WallDetector(cfg)
        val tape = TradeTape()
        val b = base()
        val p = bestBid - 2 * tick
        b.bids[p] = 2000.0
        run(d, b, 1, tape)
        tape.add(AggTrade(1, p, 800.0, 1_200, buyerMaker = true)) // %40 işlem, %60 iptal
        b.bids.remove(p)
        val e = run(d, b, 2, tape).single()
        assertEquals(WallCause.PARTIAL, e.cause)
    }

    @Test
    fun hysteresis_smallDipDoesNotEmitDisappear() {
        val d = WallDetector(cfg)
        val tape = TradeTape()
        val b = base()
        val p = bestBid - 2 * tick
        b.bids[p] = 1000.0
        run(d, b, 1, tape)
        b.bids[p] = 420.0  // eşik 500, çıkış eşiği 250 → hâlâ takipte (küçüldü olayı)
        val e = run(d, b, 2, tape)
        assertEquals(WallKind.SHRINK, e.single().kind)
        assertEquals(1, d.activeCount)
    }

    @Test
    fun synthMarket_producesBothCauses() {
        val s = Synth(1_800_000_000L, seed = 7)
        val all = (0 until 4000).flatMap { s.step().walls }
        assertTrue(all.any { it.kind == WallKind.APPEAR })
        val gone = all.filter { it.kind == WallKind.DISAPPEAR }
        assertTrue("kaybolan duvar yok", gone.isNotEmpty())
        assertTrue(gone.any { it.cause == WallCause.FILLED })
        assertTrue(gone.any { it.cause == WallCause.CANCELLED })
    }
}
