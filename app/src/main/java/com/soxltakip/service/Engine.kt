package com.soxltakip.service

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.StatFs
import android.util.Log
import com.soxltakip.Settings
import com.soxltakip.collector.Collector
import com.soxltakip.collector.CollectorConfig
import com.soxltakip.core.Js
import com.soxltakip.core.WallConfig
import com.soxltakip.data.Archive
import com.soxltakip.data.Db
import com.soxltakip.data.DbWriter
import com.soxltakip.data.SqliteRepository
import com.soxltakip.net.BinanceRest
import com.soxltakip.web.AssetSource
import com.soxltakip.web.AuthManager
import com.soxltakip.web.StatusProvider
import com.soxltakip.web.WebServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Toplayıcı + veritabanı + web sunucusu + bakım işlerini bir arada çalıştırır. */
class Engine(private val ctx: Context, private val settings: Settings) : StatusProvider {

    private val tag = "SoxlTakip"
    private val sym = settings.symbol
    private val btcSym = settings.btcSymbol
    private val band = settings.bandPct

    val db = Db(ctx, sym)
    val writer = DbWriter(db)
    val archive = Archive(db, File(ctx.filesDir, "arsiv_${sym.lowercase()}"), ::log)
    val repo = SqliteRepository(db, archive)
    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    private val rest = BinanceRest(http, log = ::log)
    private val liveFlow = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val auth = AuthManager(settings)

    val collector = Collector(
        cfg = CollectorConfig(
            symbol = sym, btcSymbol = btcSym, bandPct = band, minLevels = settings.minLevels,
            wall = WallConfig(multiple = settings.wallMultiple, minNotional = settings.wallMinUsdt, bandPct = band)
        ),
        rest = rest, http = http, sink = writer, store = repo,
        onTick = { row -> liveFlow.tryEmit("{\"type\":\"tick\",\"row\":$row,\"status\":${statusJson()}}") },
        logger = { Log.i(tag, it) }
    )

    private val web = WebServer(settings.port, repo, this, auth, AssetSource { path ->
        try { ctx.assets.open("web/$path").use { it.readBytes() } } catch (e: IOException) { null }
    }, ::log)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val tailscale = TailscaleGuard(ctx, ::log)
    @Volatile var webError: String? = null
        private set

    fun log(msg: String) {
        Log.i(tag, msg)
        writer.log(System.currentTimeMillis(), msg)
    }

    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null

    private fun watchNetwork() {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            private var current: android.net.Network? = null
            private var initialized = false
            override fun onAvailable(network: android.net.Network) {
                // Kayıt anında mevcut ağ için de çağrılır: ilkini yok say
                if (!initialized) { initialized = true; current = network; return }
                if (network != current) { current = network; collector.onNetworkChanged("yeni ağ") }
            }
            override fun onLost(network: android.net.Network) {
                if (network == current) { current = null; collector.onNetworkChanged("ağ kayboldu") }
            }
        }
        try { cm.registerDefaultNetworkCallback(cb); netCallback = cb } catch (e: Exception) { log("Ağ izlenemiyor: ${e.message}") }
    }

    fun start() {
        collector.start()
        watchNetwork()
        try { web.start() } catch (e: Exception) {
            webError = "Web sunucusu başlatılamadı (port ${settings.port}): ${e.message}"
            log(webError!!)
        }
        scope.launch {
            while (isActive) {
                delay(1_000)
                try { writer.flush() } catch (e: Exception) {
                    Log.e(tag, "Yazma hatası", e)
                    if (e is android.database.sqlite.SQLiteFullException) try { archive.enforceDiskLimit() } catch (_: Exception) {}
                }
            }
        }
        scope.launch {
            delay(5_000)
            while (isActive) {
                try { tailscale.check() } catch (_: Exception) {}
                delay(20_000)
            }
        }
        scope.launch {
            delay(60_000)
            while (isActive) {
                maintenance()
                delay(10 * 60_000L)
            }
        }
    }

    fun maintenance() {
        try {
            archive.archivePastDays()
            archive.applyRetention(settings.retentionDays)
            archive.enforceDiskLimit(0.85)
            repo.pruneLogs(System.currentTimeMillis() - 60L * 24 * 3600 * 1000)
        } catch (e: Exception) {
            log("Bakım hatası: ${e.message}")
        }
    }

    fun stop() {
        netCallback?.let { cb ->
            try { ctx.getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        }
        collector.stop()
        try { web.stop() } catch (_: Exception) {}
        scope.cancel()
        try { writer.flush() } catch (_: Exception) {}
        try { db.close() } catch (_: Exception) {}
    }

    // ---------------- StatusProvider
    override val live: SharedFlow<String> get() = liveFlow
    override fun tickSize(): Double = collector.state.tickSize
    override fun mainSymbol(): String = sym
    override fun btcSymbol(): String = btcSym
    override fun bandPct(): Double = band

    @Volatile private var batteryCache: Pair<Long, Pair<Int, Boolean>>? = null
    @Volatile private var diskCache: Pair<Long, DiskInfo>? = null

    data class DiskInfo(val usedPct: Double, val freeBytes: Long, val dbBytes: Long, val archiveBytes: Long)

    fun battery(): Pair<Int, Boolean> {
        val c = batteryCache
        if (c != null && System.currentTimeMillis() - c.first < 15_000) return c.second
        val i: Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val v = (if (level >= 0 && scale > 0) level * 100 / scale else -1) to plugged
        batteryCache = System.currentTimeMillis() to v
        return v
    }

    fun disk(): DiskInfo {
        val c = diskCache
        if (c != null && System.currentTimeMillis() - c.first < 30_000) return c.second
        val st = StatFs(ctx.filesDir.absolutePath)
        val used = 1.0 - st.availableBytes.toDouble() / st.totalBytes
        val v = DiskInfo(used * 100, st.availableBytes, try { repo.dbFileBytes() } catch (e: Exception) { 0 }, archive.totalBytes())
        diskCache = System.currentTimeMillis() to v
        return v
    }

    override fun statusJson(): String {
        val s = collector.state
        val now = System.currentTimeMillis()
        val (bat, chg) = battery()
        val d = disk()
        val sb = StringBuilder(512)
        sb.append("{\"connected\":").append(s.connected)
        sb.append(",\"bookSynced\":").append(s.bookSynced)
        sb.append(",\"lastDataAgeSec\":").append(if (s.lastMsgMs > 0) (now - s.lastMsgMs) / 1000 else -1)
        sb.append(",\"lastRecordAgeSec\":").append(if (s.lastRecordMs > 0) (now - s.lastRecordMs) / 1000 else -1)
        sb.append(",\"recordsToday\":").append(s.recordsToday)
        sb.append(",\"resyncsToday\":").append(s.resyncsToday)
        sb.append(",\"gapsToday\":").append(s.gapsToday)
        sb.append(",\"wallEventsToday\":").append(s.wallEventsToday)
        sb.append(",\"backfill\":").append(s.backfillRunning)
        sb.append(",\"lastError\":").append(s.lastError?.let { Js.quote(it) } ?: "null")
        sb.append(",\"webError\":").append(webError?.let { Js.quote(it) } ?: "null")
        sb.append(",\"ws\":").append(Js.quote(s.wsUrl))
        sb.append(",\"rest\":").append(Js.quote(rest.currentBase))
        sb.append(",\"symbol\":").append(Js.quote(sym)).append(",\"btcSymbol\":").append(Js.quote(btcSym))
        sb.append(",\"price\":"); Js.appendNum(sb, s.lastPrice, 6)
        sb.append(",\"btc\":"); Js.appendNum(sb, s.lastBtc, 2)
        sb.append(",\"imbalance\":"); Js.appendNum(sb, s.lastImbalance, 4)
        sb.append(",\"tailscale\":").append(tailscale.connected)
        sb.append(",\"queue\":").append(writer.queued)
        sb.append(",\"uptimeSec\":").append(if (s.startedAtMs > 0) (now - s.startedAtMs) / 1000 else 0)
        sb.append(",\"disk\":{\"usedPct\":"); Js.appendNum(sb, d.usedPct, 1)
        sb.append(",\"freeGb\":"); Js.appendNum(sb, d.freeBytes / 1e9, 1)
        sb.append(",\"dbMb\":"); Js.appendNum(sb, d.dbBytes / 1e6, 1)
        sb.append(",\"archiveMb\":"); Js.appendNum(sb, d.archiveBytes / 1e6, 1)
        sb.append("},\"battery\":{\"level\":").append(bat).append(",\"charging\":").append(chg).append('}')
        sb.append(",\"now\":").append(now)
        sb.append('}')
        return sb.toString()
    }
}
