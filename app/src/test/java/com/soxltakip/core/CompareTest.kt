package com.soxltakip.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CompareTest {

    private fun ts(iso: String) = Instant.parse(iso).epochSecond

    @Test
    fun usSessionMask_handlesOpenCloseWeekendAndDst() {
        // Kış (EST, UTC-5): 09:30 NY = 14:30 UTC
        val tue = ts("2026-12-08T14:29:58Z")
        val m = Compare.usSessionMask(tue, 4)
        assertFalse(m[0]); assertFalse(m[1]); assertTrue(m[2]); assertTrue(m[3])
        // 16:00 NY = 21:00 UTC → kapalı
        val close = Compare.usSessionMask(ts("2026-12-08T20:59:59Z"), 2)
        assertTrue(close[0]); assertFalse(close[1])
        // Cumartesi kapalı
        assertFalse(Compare.usSessionMask(ts("2026-12-12T16:00:00Z"), 1)[0])
        // Yaz (EDT, UTC-4): 09:30 NY = 13:30 UTC
        assertTrue(Compare.usSessionMask(ts("2026-07-07T13:30:00Z"), 1)[0])
        assertFalse(Compare.usSessionMask(ts("2026-07-07T13:29:59Z"), 1)[0])
    }

    @Test
    fun recoversLeadLagAndBetaBetweenTwoSymbols() {
        // Salı 13:00 NY'dan önce başla: aralığın bir kısmı seans dışı, kalanı seans içi
        val start = ts("2026-12-08T12:30:00Z")
        val n = 4 * 3600
        // İki sembol aynı BTC yolunu paylaşır: hedef BTC'yi 3 sn, referans 1 sn gecikmeyle izler
        val target = Synth(start, beta = 1.5, lag = 3, seed = 5, btcSeed = 77)
        val ref = Synth(start, beta = 1.0, lag = 1, seed = 9, btcSeed = 77, v0 = 130.0)
        val tRows = ArrayList<SummaryRow>(n); val rRows = ArrayList<SummaryRow>(n)
        repeat(n) { tRows.add(target.step().row); rRows.add(ref.step().row) }
        val end = start + n - 1
        val pair = Compare.pair(start, end, Series.fromRows(start, end, tRows), Series.fromRows(start, end, rRows))
        val r = Compare.run(pair, "SOXLB", "NVDAB")

        assertEquals(listOf("all", "us", "off"), r.segments.map { it.key })
        val all = r.segments[0]
        // SOXLB, NVDAB'den 2 sn sonra hareket ediyor
        assertEquals(2, all.lag.peakLag)
        val h1m = all.horizons.first { it.h == 60 }
        // Referansın kendi gürültüsü betayı 1,5'in biraz altına çeker (regresyon zayıflaması)
        assertTrue("beta=${h1m.beta}", h1m.beta in 0.8..1.6)
        assertTrue(h1m.corr > 0.6)
        assertTrue(r.summary.any { it.contains("NVDAB, SOXLB'den ~2 sn önde") })
        assertTrue(r.summary.any { it.startsWith("ABD seansında") })

        val js = Json.parseToJsonElement(Compare.toJson(r).toString()).jsonObject
        assertEquals(3, js["segments"]!!.jsonArray.size)
        assertEquals(2, js["segments"]!!.jsonArray[0].jsonObject["peakLag"]!!.jsonPrimitive.int)
        assertEquals(61, js["segments"]!!.jsonArray[0].jsonObject["profile"]!!.jsonArray.size)
    }

    @Test
    fun emptyOrDisjointDataDoesNotCrash() {
        val start = 1_800_000_000L
        val a = Series(start, 100); val b = Series(start, 100)
        val r = Compare.run(Compare.pair(start, start + 99, a, b), "A", "B")
        assertTrue(r.summary.isNotEmpty())
        Compare.toJson(r).toString()
    }
}
