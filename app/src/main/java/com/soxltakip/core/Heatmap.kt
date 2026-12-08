package com.soxltakip.core

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * Emir defteri ısı haritası: zaman (sütun) × fiyat (satır) → ortalama bekleyen miktar.
 * Her sütun, o zaman dilimindeki snapshot'ların ortalamasıdır.
 */
class HeatmapBuilder(
    val from: Long,
    val to: Long,
    maxCols: Int,
    val pMin: Double,
    val pMax: Double,
    maxRows: Int,
    tick: Double
) {
    val span = (to - from + 1).coerceAtLeast(1)
    val cols: Int = minOf(maxCols.toLong(), span).toInt().coerceAtLeast(1)
    val tStep: Double = span.toDouble() / cols
    val pStep: Double
    val rows: Int

    init {
        val t = if (tick > 0) tick else 0.01
        val raw = (pMax - pMin) / maxRows
        pStep = max(t, ceil(raw / t - 1e-9) * t)
        rows = (floor((pMax - pMin) / pStep).toInt() + 1).coerceAtLeast(1)
    }

    private val bid = DoubleArray(cols * rows)
    private val ask = DoubleArray(cols * rows)
    private val cnt = IntArray(cols)
    private val midSum = DoubleArray(cols)
    var snapshots = 0
        private set

    fun col(ts: Long): Int = ((ts - from) / tStep).toInt()

    fun add(ts: Long, mid: Double, blob: ByteArray) {
        if (ts < from || ts > to) return
        val c = col(ts).coerceIn(0, cols - 1)
        val d = try { SnapshotCodec.decode(blob) } catch (e: Exception) { return }
        cnt[c]++
        midSum[c] += mid
        snapshots++
        for (l in d.bids) {
            val r = row(l.price) ?: continue
            bid[c * rows + r] += l.qty
        }
        for (l in d.asks) {
            val r = row(l.price) ?: continue
            ask[c * rows + r] += l.qty
        }
    }

    private fun row(p: Double): Int? {
        if (p < pMin || p > pMax + pStep) return null
        val r = floor((p - pMin) / pStep + 1e-9).toInt()
        return if (r in 0 until rows) r else null
    }

    /** Sıkıştırılmış JSON: cells = [sütun, satır, miktar, taraf(1 alış/-1 satış), ...] */
    fun toJson(): String {
        val sb = StringBuilder(64 * 1024)
        sb.append("{\"from\":").append(from).append(",\"to\":").append(to)
        sb.append(",\"cols\":").append(cols).append(",\"rows\":").append(rows)
        sb.append(",\"tStep\":"); Js.appendNum(sb, tStep, 4)
        sb.append(",\"p0\":"); Js.appendNum(sb, pMin, 8)
        sb.append(",\"pStep\":"); Js.appendNum(sb, pStep, 8)
        sb.append(",\"snapshots\":").append(snapshots)
        sb.append(",\"mid\":[")
        for (c in 0 until cols) {
            if (c > 0) sb.append(',')
            if (cnt[c] == 0) sb.append("null") else Js.appendNum(sb, midSum[c] / cnt[c], 6)
        }
        sb.append("],\"cells\":[")
        var first = true
        var maxV = 0.0
        for (c in 0 until cols) {
            val n = cnt[c]
            if (n == 0) continue
            for (r in 0 until rows) {
                val b = bid[c * rows + r] / n
                val a = ask[c * rows + r] / n
                if (b <= 0 && a <= 0) continue
                val side = if (b >= a) 1 else -1
                val v = if (b >= a) b else a
                if (v > maxV) maxV = v
                if (!first) sb.append(',')
                first = false
                sb.append(c).append(',').append(r).append(',')
                Js.appendNum(sb, v, 3)
                sb.append(',').append(side)
            }
        }
        sb.append("],\"max\":"); Js.appendNum(sb, maxV, 3)
        sb.append('}')
        return sb.toString()
    }
}
