package com.soxltakip.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AnalysisTest {

    @Test
    fun pearsonAndBeta() {
        val x = doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0, Double.NaN)
        val y = doubleArrayOf(2.0, 4.0, 6.0, 8.0, 10.0, 99.0)
        val c = Stats.corr(x, y)
        assertEquals(1.0, c.r, 1e-12)
        assertEquals(2.0, c.beta, 1e-12)
        assertEquals(5, c.n)
    }

    @Test
    fun multiR2_recoversPlantedModel() {
        val rnd = java.util.Random(1)
        val n = 5000
        val a = DoubleArray(n) { rnd.nextGaussian() }
        val b = DoubleArray(n) { rnd.nextGaussian() }
        val y = DoubleArray(n) { 2 * a[it] - b[it] + rnd.nextGaussian() }
        val (r2, cnt) = Stats.multiR2(listOf(a, b), y)
        assertEquals(n, cnt)
        // gerçek R² = 5 / 6
        assertEquals(5.0 / 6.0, r2, 0.02)
    }

    private val synthAnalysis: Pair<Series, Analysis.Result> by lazy {
        val start = 1_800_000_000L
        val s = Synth(start, beta = 1.5, lag = 3, seed = 11, imbDrift = 0.00008)
        val n = 6 * 3600
        val rows = ArrayList<SummaryRow>(n)
        val walls = ArrayList<WallEvent>()
        repeat(n) { val x = s.step(); rows.add(x.row); walls.addAll(x.walls) }
        val series = Series.fromRows(start, start + n - 1, rows)
        series to Analysis.run(series, walls)
    }

    @Test
    fun betaIsRecovered() {
        val r = synthAnalysis.second
        val h1m = r.horizons.first { it.h == 60 }
        assertEquals("1 dk beta", 1.5, h1m.beta, 0.25)
        assertTrue(h1m.corr > 0.7)
        val h1s = r.horizons.first { it.h == 1 }
        // 3 sn gecikme yüzünden saniyelik korelasyon dakikalıktan çok düşük olmalı
        assertTrue("1sn=${h1s.corr} 1dk=${h1m.corr}", h1s.corr < h1m.corr - 0.2)
    }

    @Test
    fun lagIsRecovered() {
        val r = synthAnalysis.second
        assertEquals(3, r.lag.peakLag)
        assertTrue(r.lag.peakCorr > 0.5)
        val ev = r.event
        assertTrue("olay sayısı ${ev.count}", ev.count >= 20)
        assertNotNull(ev.halfTime)
        // BTC hareketi bittikten ~0–5 sn içinde tepkinin yarısı
        assertTrue("yarı tepki ${ev.halfTime}", ev.halfTime!! in -5..6)
        assertEquals(1.5, ev.passThrough, 0.35)
    }

    @Test
    fun imbalanceHasPredictivePower() {
        val r = synthAnalysis.second
        val p30 = r.predict.first { it.h == 30 }
        assertTrue("R²=${p30.multiR2}", p30.multiR2 > 0.0005)
        val bestCorr = p30.features.maxOf { it.corr }
        assertTrue("corr=$bestCorr", bestCorr > 0.02)
    }

    @Test
    fun wallGroupsComputed() {
        val r = synthAnalysis.second
        assertTrue(r.walls.isNotEmpty())
        assertTrue(r.walls.any { it.group.contains("belirdi") && it.n > 0 })
    }

    @Test
    fun summaryAndJsonAreWellFormed() {
        val r = synthAnalysis.second
        assertTrue(r.summary.any { it.startsWith("Beta:") })
        assertTrue(r.summary.any { it.contains("~3 sn") })
        val js = Json.parseToJsonElement(Analysis.toJson(r).toString()).jsonObject
        assertEquals(4, js["corr"]!!.jsonArray.size)
        assertEquals(3, js["lag"]!!.jsonObject["peakLag"]!!.jsonPrimitive.int)
        assertEquals(3, js["predict"]!!.jsonArray.size)
    }

    @Test
    fun handlesEmptyAndShortSeries() {
        val s = Series.fromRows(0, 59, emptyList())
        val r = Analysis.run(s, emptyList())
        assertTrue(r.horizons.all { it.corr.isNaN() })
        assertTrue(r.summary.isNotEmpty())
        Json.parseToJsonElement(Analysis.toJson(r).toString())
    }

    @Test
    fun forwardFillRespectsStaleness() {
        val a = doubleArrayOf(1.0, Double.NaN, Double.NaN, Double.NaN, 2.0)
        Series.ffill(a, 2)
        assertEquals(1.0, a[2], 0.0)
        assertTrue(a[3].isNaN())
        assertTrue(abs(a[4] - 2.0) < 1e-12)
    }
}
