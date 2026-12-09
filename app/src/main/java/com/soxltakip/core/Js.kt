package com.soxltakip.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** Küçük JSON yardımcıları: NaN/Infinity → null. */
object Js {
    fun num(d: Double, digits: Int = -1): JsonElement {
        if (d.isNaN() || d.isInfinite()) return JsonNull
        if (digits < 0) return JsonPrimitive(d)
        return JsonPrimitive(round(d, digits))
    }

    fun round(d: Double, digits: Int): Double {
        if (d.isNaN() || d.isInfinite()) return d
        val f = Math.pow(10.0, digits.toDouble())
        return Math.round(d * f) / f
    }

    fun arr(values: DoubleArray, digits: Int = -1): JsonArray = JsonArray(values.map { num(it, digits) })

    /** Hızlı sütun yazımı: StringBuilder'a sayı ekler (NaN → null). */
    fun appendNum(sb: StringBuilder, d: Double, digits: Int = 8) {
        if (d.isNaN() || d.isInfinite()) { sb.append("null"); return }
        val r = round(d, digits)
        if (r == Math.floor(r) && kotlin.math.abs(r) < 1e15) sb.append(r.toLong()) else sb.append(r)
    }

    fun quote(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /** "SOXLBUSDT" → "SOXLB" (ekranda kısa ad). */
    fun short(symbol: String): String = symbol.removeSuffix("USDT").removeSuffix("USDC").ifEmpty { symbol }
}
