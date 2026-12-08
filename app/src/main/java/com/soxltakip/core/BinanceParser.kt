package com.soxltakip.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** Birleşik akıştan (combined stream) gelen mesaj türleri. */
sealed class StreamMsg {
    abstract val symbol: String
    data class Depth(override val symbol: String, val update: DepthUpdate) : StreamMsg()
    data class Trade(override val symbol: String, val trade: AggTrade) : StreamMsg()
    data class KlineMsg(override val symbol: String, val interval: String, val kline: Kline) : StreamMsg()
    data class Unknown(override val symbol: String, val raw: String) : StreamMsg()
}

object BinanceParser {
    private val json = Json { ignoreUnknownKeys = true }

    private fun s(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.content
    private fun l(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.long

    private fun levels(arr: JsonElement?): List<Level> {
        if (arr == null) return emptyList()
        val a = arr.jsonArray
        val out = ArrayList<Level>(a.size)
        for (e in a) {
            val p = e.jsonArray
            out.add(Level(Num.parseE8(p[0].jsonPrimitive.content), p[1].jsonPrimitive.content.toDouble()))
        }
        return out
    }

    /** {"stream":"x","data":{...}} biçimindeki birleşik akış mesajı. */
    fun parseStream(text: String): StreamMsg {
        val root = json.parseToJsonElement(text).jsonObject
        val stream = root["stream"]?.jsonPrimitive?.content ?: ""
        val data = root["data"]?.jsonObject ?: return StreamMsg.Unknown("", text)
        val sym = (data["s"]?.jsonPrimitive?.content ?: stream.substringBefore('@')).uppercase()
        return when (data["e"]?.jsonPrimitive?.content) {
            "depthUpdate" -> StreamMsg.Depth(sym, parseDepthUpdate(data))
            "aggTrade" -> StreamMsg.Trade(sym, parseAggTradeWs(data))
            "kline" -> {
                val k = data["k"]!!.jsonObject
                StreamMsg.KlineMsg(sym, s(k, "i"), Kline(
                    openTime = l(k, "t"),
                    open = s(k, "o").toDouble(), high = s(k, "h").toDouble(),
                    low = s(k, "l").toDouble(), close = s(k, "c").toDouble(),
                    volume = s(k, "v").toDouble(), quoteVolume = s(k, "q").toDouble(),
                    trades = l(k, "n"), takerBuyVolume = s(k, "V").toDouble(),
                    closed = k["x"]!!.jsonPrimitive.boolean
                ))
            }
            else -> StreamMsg.Unknown(sym, text)
        }
    }

    fun parseDepthUpdate(d: JsonObject) = DepthUpdate(
        eventTime = l(d, "E"), firstId = l(d, "U"), lastId = l(d, "u"),
        bids = levels(d["b"]), asks = levels(d["a"])
    )

    fun parseAggTradeWs(d: JsonObject) = AggTrade(
        id = l(d, "a"), priceE8 = Num.parseE8(s(d, "p")), qty = s(d, "q").toDouble(),
        timeMs = l(d, "T"), buyerMaker = d["m"]!!.jsonPrimitive.boolean
    )

    /** REST /api/v3/depth yanıtı. */
    fun parseSnapshot(text: String): DepthSnapshot {
        val o = json.parseToJsonElement(text).jsonObject
        return DepthSnapshot(l(o, "lastUpdateId"), levels(o["bids"]), levels(o["asks"]))
    }

    /** REST /api/v3/aggTrades yanıtı (aynı alan adları). */
    fun parseAggTrades(text: String): List<AggTrade> =
        json.parseToJsonElement(text).jsonArray.map { parseAggTradeWs(it.jsonObject) }

    /** REST /api/v3/klines yanıtı. */
    fun parseKlines(text: String): List<Kline> = json.parseToJsonElement(text).jsonArray.map { e ->
        val a = e.jsonArray
        Kline(
            openTime = a[0].jsonPrimitive.long,
            open = a[1].jsonPrimitive.content.toDouble(), high = a[2].jsonPrimitive.content.toDouble(),
            low = a[3].jsonPrimitive.content.toDouble(), close = a[4].jsonPrimitive.content.toDouble(),
            volume = a[5].jsonPrimitive.content.toDouble(), quoteVolume = a[7].jsonPrimitive.content.toDouble(),
            trades = a[8].jsonPrimitive.long, takerBuyVolume = a[9].jsonPrimitive.content.toDouble(),
            closed = true
        )
    }

    fun parseServerTime(text: String): Long = l(json.parseToJsonElement(text).jsonObject, "serverTime")

    /** exchangeInfo içinden PRICE_FILTER tickSize (1e8 ölçekli). */
    fun parseTickSizeE8(text: String, symbol: String): Long? {
        val o = json.parseToJsonElement(text).jsonObject
        val syms = o["symbols"] as? JsonArray ?: return null
        for (se in syms) {
            val so = se.jsonObject
            if (so["symbol"]?.jsonPrimitive?.content != symbol) continue
            val filters = so["filters"]?.jsonArray ?: return null
            for (f in filters) {
                val fo = f.jsonObject
                if (fo["filterType"]?.jsonPrimitive?.content == "PRICE_FILTER") {
                    return Num.parseE8(fo["tickSize"]!!.jsonPrimitive.content)
                }
            }
        }
        return null
    }
}
