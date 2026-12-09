package com.soxltakip

import android.content.Context
import com.soxltakip.web.AuthStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** Uygulama ayarları (SharedPreferences). */
class Settings(context: Context) : AuthStore {
    private val p = context.getSharedPreferences("ayarlar", Context.MODE_PRIVATE)

    var symbol: String
        get() = p.getString("symbol", "SOXLBUSDT")!!
        set(v) = p.edit().putString("symbol", v.trim().uppercase()).apply()

    var btcSymbol: String
        get() = p.getString("btcSymbol", "BTCUSDT")!!
        set(v) = p.edit().putString("btcSymbol", v.trim().uppercase()).apply()

    /** Ana sembolle birlikte tam olarak kaydedilen ek semboller (Binance spot). */
    var extraSymbols: List<String>
        get() = parseSymbols(p.getString("extraSymbols", DEFAULT_EXTRAS)!!)
        set(v) = p.edit().putString("extraSymbols", v.joinToString(",")).apply()

    /** Kaydedilen seviyelerin orta fiyata uzaklığı (yüzde). */
    var bandPct: Double
        get() = p.getFloat("bandPct", 2.0f).toDouble()
        set(v) = p.edit().putFloat("bandPct", v.toFloat()).apply()

    var minLevels: Int
        get() = p.getInt("minLevels", 100)
        set(v) = p.edit().putInt("minLevels", v).apply()

    var wallMultiple: Double
        get() = p.getFloat("wallMultiple", 5.0f).toDouble()
        set(v) = p.edit().putFloat("wallMultiple", v.toFloat()).apply()

    var wallMinUsdt: Double
        get() = p.getFloat("wallMinUsdt", 5000f).toDouble()
        set(v) = p.edit().putFloat("wallMinUsdt", v.toFloat()).apply()

    var retentionDays: Int
        get() = p.getInt("retentionDays", 30)
        set(v) = p.edit().putInt("retentionDays", v).apply()

    var port: Int
        get() = p.getInt("port", 8000)
        set(v) = p.edit().putInt("port", v).apply()

    /** Kullanıcı kaydı başlattı mı? (açılışta ve bekçide yeniden başlatma için) */
    var desiredRunning: Boolean
        get() = p.getBoolean("desiredRunning", false)
        set(v) = p.edit().putBoolean("desiredRunning", v).apply()

    var setupDone: Boolean
        get() = p.getBoolean("setupDone", false)
        set(v) = p.edit().putBoolean("setupDone", v).apply()

    var pwHash: String?
        get() = p.getString("pwHash", null)
        set(v) = p.edit().putString("pwHash", v).apply()

    override fun passwordHash(): String? = pwHash

    companion object {
        const val DEFAULT_EXTRAS = "NVDABUSDT,QQQBUSDT,MUBUSDT,AMDBUSDT,TSMBUSDT,AVGOBUSDT"
        const val MAX_EXTRAS = 10

        /** "nvdabusdt, QQQBUSDT;x" → [NVDABUSDT, QQQBUSDT]; geçersizler ve tekrarlar atılır. */
        fun parseSymbols(text: String): List<String> =
            text.split(',', ' ', ';', '\n').map { it.trim().uppercase() }
                .filter { Regex("[A-Z0-9]{5,20}").matches(it) }.distinct().take(MAX_EXTRAS)
    }

    override fun loadSessions(): Map<String, Long> {
        val s = p.getString("sessions", null) ?: return emptyMap()
        return try {
            Json.parseToJsonElement(s).jsonObject.mapValues { it.value.jsonPrimitive.long }
        } catch (e: Exception) { emptyMap() }
    }

    override fun saveSessions(sessions: Map<String, Long>) {
        p.edit().putString("sessions", JsonObject(sessions.mapValues { JsonPrimitive(it.value) }).toString()).apply()
    }
}
