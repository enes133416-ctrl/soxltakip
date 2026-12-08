package com.soxltakip.core

import kotlin.math.sqrt

object Stats {

    class Corr(val r: Double, val beta: Double, val n: Int)

    /** NaN içeren çiftleri atlayarak Pearson korelasyonu ve y~x eğimi (beta). */
    fun corr(x: DoubleArray, y: DoubleArray): Corr {
        var n = 0
        var sx = 0.0; var sy = 0.0
        for (i in x.indices) {
            val a = x[i]; val b = y[i]
            if (a.isNaN() || b.isNaN() || a.isInfinite() || b.isInfinite()) continue
            sx += a; sy += b; n++
        }
        if (n < 3) return Corr(Double.NaN, Double.NaN, n)
        val mx = sx / n; val my = sy / n
        var sxx = 0.0; var syy = 0.0; var sxy = 0.0
        for (i in x.indices) {
            val a = x[i]; val b = y[i]
            if (a.isNaN() || b.isNaN() || a.isInfinite() || b.isInfinite()) continue
            val dx = a - mx; val dy = b - my
            sxx += dx * dx; syy += dy * dy; sxy += dx * dy
        }
        val r = if (sxx > 0 && syy > 0) sxy / sqrt(sxx * syy) else Double.NaN
        val beta = if (sxx > 0) sxy / sxx else Double.NaN
        return Corr(r, beta, n)
    }

    fun corr(x: List<Double>, y: List<Double>) = corr(x.toDoubleArray(), y.toDoubleArray())

    fun mean(v: DoubleArray): Double {
        var s = 0.0; var n = 0
        for (d in v) if (!d.isNaN()) { s += d; n++ }
        return if (n == 0) Double.NaN else s / n
    }

    fun median(v: DoubleArray): Double {
        val a = v.filter { !it.isNaN() }.sorted()
        if (a.isEmpty()) return Double.NaN
        return if (a.size % 2 == 1) a[a.size / 2] else (a[a.size / 2 - 1] + a[a.size / 2]) / 2
    }

    fun quantile(v: DoubleArray, q: Double): Double {
        val a = v.filter { !it.isNaN() && !it.isInfinite() }.sorted()
        if (a.isEmpty()) return Double.NaN
        val idx = ((a.size - 1) * q).toInt().coerceIn(0, a.size - 1)
        return a[idx]
    }

    /**
     * Çoklu doğrusal regresyon (kesişimli) R². features: her biri y ile aynı uzunlukta.
     * NaN içeren satırlar atlanır. Normal denklemler Gauss eliminasyonuyla çözülür.
     */
    fun multiR2(features: List<DoubleArray>, y: DoubleArray): Pair<Double, Int> {
        val k = features.size + 1
        val xtx = Array(k) { DoubleArray(k) }
        val xty = DoubleArray(k)
        var n = 0
        var sy = 0.0; var syy = 0.0
        val row = DoubleArray(k)
        outer@ for (i in y.indices) {
            val yi = y[i]
            if (yi.isNaN() || yi.isInfinite()) continue
            row[0] = 1.0
            for (j in features.indices) {
                val v = features[j][i]
                if (v.isNaN() || v.isInfinite()) continue@outer
                row[j + 1] = v
            }
            for (a in 0 until k) {
                xty[a] += row[a] * yi
                for (b in 0 until k) xtx[a][b] += row[a] * row[b]
            }
            sy += yi; syy += yi * yi; n++
        }
        if (n <= k + 2) return Double.NaN to n
        val beta = solve(xtx, xty) ?: return Double.NaN to n
        // SSE = y'y - 2b'X'y + b'X'Xb
        var bxty = 0.0
        for (a in 0 until k) bxty += beta[a] * xty[a]
        var bxtxb = 0.0
        for (a in 0 until k) for (b in 0 until k) bxtxb += beta[a] * xtx[a][b] * beta[b]
        val sse = syy - 2 * bxty + bxtxb
        val sst = syy - sy * sy / n
        if (sst <= 0) return Double.NaN to n
        return (1 - sse / sst).coerceIn(0.0, 1.0) to n
    }

    /** Ax = b, kısmi pivotlamalı Gauss. Tekil ise null. */
    fun solve(aIn: Array<DoubleArray>, bIn: DoubleArray): DoubleArray? {
        val n = bIn.size
        val a = Array(n) { aIn[it].copyOf() }
        val b = bIn.copyOf()
        for (c in 0 until n) {
            var p = c
            for (r in c + 1 until n) if (kotlin.math.abs(a[r][c]) > kotlin.math.abs(a[p][c])) p = r
            if (kotlin.math.abs(a[p][c]) < 1e-18) return null
            val tmp = a[c]; a[c] = a[p]; a[p] = tmp
            val tb = b[c]; b[c] = b[p]; b[p] = tb
            for (r in c + 1 until n) {
                val f = a[r][c] / a[c][c]
                if (f == 0.0) continue
                for (k in c until n) a[r][k] -= f * a[c][k]
                b[r] -= f * b[c]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var s = b[r]
            for (k in r + 1 until n) s -= a[r][k] * x[k]
            x[r] = s / a[r][r]
        }
        return x
    }
}
