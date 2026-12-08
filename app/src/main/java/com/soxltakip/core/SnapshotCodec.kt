package com.soxltakip.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Seviye snapshot'larını küçük bir ikili blob olarak saklar (saniyede ~1 KB):
 *  [1 bayt sürüm=1][varint birim(E8)][varint nBid][varint nAsk][varlong refE8 = en iyi alış]
 *  alışlar: her seviye için varint (önceki - fiyat)/birim, float32 miktar
 *  satışlar: ilk fiyat ref'ten, sonra öncekinden: varint (fiyat - önceki)/birim, float32 miktar
 */
object SnapshotCodec {

    data class Decoded(val bids: List<Level>, val asks: List<Level>)

    fun encode(bids: List<Level>, asks: List<Level>, tickE8: Long): ByteArray {
        val ref = bids.firstOrNull()?.priceE8 ?: asks.firstOrNull()?.priceE8 ?: 0L
        var unit = if (tickE8 > 0) tickE8 else 1L
        // Tüm farklar birimin katı değilse birimi 1'e düşür.
        fun ok(): Boolean {
            var prev = ref
            for (l in bids) { if ((prev - l.priceE8) % unit != 0L) return false; prev = l.priceE8 }
            prev = ref
            for (l in asks) { if ((l.priceE8 - prev) % unit != 0L) return false; prev = l.priceE8 }
            return true
        }
        if (!ok()) unit = 1L
        val out = ByteArrayOutputStream(16 + (bids.size + asks.size) * 6)
        out.write(1)
        writeVarLong(out, unit)
        writeVarLong(out, bids.size.toLong())
        writeVarLong(out, asks.size.toLong())
        writeVarLong(out, zigzag(ref))
        val fb = ByteArray(4)
        var prev = ref
        for (l in bids) {
            writeVarLong(out, (prev - l.priceE8) / unit); prev = l.priceE8
            ByteBuffer.wrap(fb).putFloat(l.qty.toFloat()); out.write(fb)
        }
        prev = ref
        for (l in asks) {
            writeVarLong(out, (l.priceE8 - prev) / unit); prev = l.priceE8
            ByteBuffer.wrap(fb).putFloat(l.qty.toFloat()); out.write(fb)
        }
        return out.toByteArray()
    }

    fun decode(data: ByteArray): Decoded {
        val r = Reader(data)
        val ver = r.byte()
        require(ver == 1) { "Bilinmeyen snapshot sürümü: $ver" }
        val unit = r.varLong()
        val nb = r.varLong().toInt()
        val na = r.varLong().toInt()
        val ref = unzigzag(r.varLong())
        val bids = ArrayList<Level>(nb)
        var prev = ref
        repeat(nb) {
            val p = prev - r.varLong() * unit
            bids.add(Level(p, r.float().toDouble())); prev = p
        }
        val asks = ArrayList<Level>(na)
        prev = ref
        repeat(na) {
            val p = prev + r.varLong() * unit
            asks.add(Level(p, r.float().toDouble())); prev = p
        }
        return Decoded(bids, asks)
    }

    private fun zigzag(v: Long) = (v shl 1) xor (v shr 63)
    private fun unzigzag(v: Long) = (v ushr 1) xor -(v and 1)

    private fun writeVarLong(out: ByteArrayOutputStream, value: Long) {
        var v = value
        require(v >= 0)
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7
        }
        out.write(v.toInt())
    }

    private class Reader(val d: ByteArray) {
        var pos = 0
        fun byte(): Int = d[pos++].toInt() and 0xFF
        fun varLong(): Long {
            var shift = 0; var result = 0L
            while (true) {
                val b = byte()
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }
        fun float(): Float { val f = ByteBuffer.wrap(d, pos, 4).float; pos += 4; return f }
    }
}
