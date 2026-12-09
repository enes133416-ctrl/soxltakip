package com.soxltakip.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.widget.Button
import android.widget.TextView
import com.soxltakip.Settings
import com.soxltakip.service.CollectorService
import com.soxltakip.ui.Ui.button
import com.soxltakip.ui.Ui.card
import com.soxltakip.ui.Ui.heading
import com.soxltakip.ui.Ui.screen
import com.soxltakip.ui.Ui.text
import com.soxltakip.ui.Ui.title
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var settings: Settings
    private lateinit var statusTv: TextView
    private lateinit var diskTv: TextView
    private lateinit var netTv: TextView
    private lateinit var logTv: TextView
    private lateinit var toggleBtn: Button
    private val handler = Handler(Looper.getMainLooper())
    private val refresher = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 2_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        if (!settings.setupDone) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        setContentView(screen {
            title("SOXLB Takip")
            text("Binance ${settings.symbol} emir defteri ve BTC etkisi kaydı", 14f, Ui.MUTED)
            card { statusTv = text("…") }
            toggleBtn = button("Başlat") {
                if (CollectorService.running) CollectorService.stop(this@MainActivity) else CollectorService.start(this@MainActivity)
                handler.postDelayed({ refresh() }, 800)
            }
            heading("Dashboard")
            card { netTv = text("…") }
            button("Dashboard'u aç") {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:${settings.port}/")))
            }
            heading("Disk")
            card { diskTv = text("…") }
            heading("Son olaylar")
            card { logTv = text("", 12f, Ui.MUTED, mono = true) }
            button("Ayarlar", 0xFF374151.toInt()) { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
            button("Kurulum / pil ayarları", 0xFF374151.toInt()) { startActivity(Intent(this@MainActivity, SetupActivity::class.java)) }
        })
    }

    override fun onResume() {
        super.onResume()
        if (::statusTv.isInitialized) handler.post(refresher)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refresher)
    }

    private fun refresh() {
        val e = CollectorService.engine
        val running = CollectorService.running
        toggleBtn.text = if (running) "Durdur" else "Başlat"
        toggleBtn.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(if (running) Ui.RED else Ui.GREEN); cornerRadius = 20f
        }
        if (e == null) {
            statusTv.text = if (running) "Başlatılıyor…" else "● Durduruldu\nKayıt yapılmıyor. Başlat'a dokunun."
            statusTv.setTextColor(if (running) Ui.YELLOW else Ui.MUTED)
        } else {
            val s = e.collector.state
            val now = System.currentTimeMillis()
            val age = if (s.lastMsgMs > 0) "${(now - s.lastMsgMs) / 1000} sn önce" else "—"
            val healthy = s.connected && s.bookSynced && now - s.lastMsgMs < 10_000
            statusTv.setTextColor(if (healthy) Ui.GREEN else if (s.connected) Ui.YELLOW else Ui.RED)
            statusTv.text = buildString {
                append(if (healthy) "● Kayıt yapılıyor" else if (s.connected) "● Bağlı, emir defteri senkronlanıyor" else "● Bağlantı yok, yeniden deneniyor")
                append("\nSon veri: $age")
                append("\nBugünkü kayıt: ${s.recordsToday} sn")
                append("\nSenkron hatası (bugün): ${s.resyncsToday} · Boşluk: ${s.gapsToday}")
                append("\nDuvar olayı (bugün): ${s.wallEventsToday}")
                if (!s.lastPrice.isNaN()) append("\n${settings.symbol}: ${"%.4f".format(s.lastPrice)}")
                if (!s.lastBtc.isNaN()) append(" · ${settings.btcSymbol}: ${"%.2f".format(s.lastBtc)}")
                if (s.backfillRunning) append("\nBoşluk dolduruluyor…")
                e.webError?.let { append("\n⚠ $it") }
                if (e.extras.isNotEmpty()) {
                    append("\n\nDiğer semboller:")
                    for (m in e.extras) {
                        val ms = m.collector.state
                        val ok = ms.connected && ms.bookSynced && now - ms.lastMsgMs < 10_000
                        append("\n${if (ok) "✓" else "…"} ${m.short}")
                        if (!ms.lastPrice.isNaN()) append("  ${"%.2f".format(ms.lastPrice)}")
                        if (!ok) append(if (ms.connected) "  (defter senkronlanıyor)" else "  (bağlanıyor)")
                    }
                }
            }
        }
        val ts = Ui.tailscaleIp()
        val lan = Ui.lanIp()
        netTv.text = buildString {
            if (ts != null) {
                append("Tailscale IP: $ts\n")
                append("Telefondan: http://$ts:${settings.port}\n")
                append("veya http://<tablet-tailscale-adı>:${settings.port}")
            } else if (CollectorService.engine?.tailscale?.vpnOnly == true) {
                append("VPN aktif (Tailscale IP okunamadı)\n")
                append("Telefondan: http://<tablet-tailscale-adı>:${settings.port}")
            } else {
                append("⚠ Tailscale bağlı değil — telefondan erişilemez.\nKayıt yine de devam ediyor. Uygulama Tailscale'e otomatik yeniden bağlanma isteği gönderir; olmazsa Tailscale'i açıp bağlanın.")
            }
            if (lan != null) append("\n\nYerel ağ: http://$lan:${settings.port}")
        }
        val st = StatFs(filesDir.absolutePath)
        val used = 100.0 * (1 - st.availableBytes.toDouble() / st.totalBytes)
        var dbBytes = 0L
        var arch = 0L
        for (sy in listOf(settings.symbol) + settings.extraSymbols) {
            val dbFile = getDatabasePath("veri_${sy.lowercase()}.db")
            dbBytes += dbFile.length() + File(dbFile.path + "-wal").length()
            arch += File(filesDir, "arsiv_${sy.lowercase()}").listFiles()?.sumOf { it.length() } ?: 0L
        }
        diskTv.text = "Disk: %%%.1f dolu · Boş: %.1f GB\nVeritabanı: %.1f MB · Arşiv: %.1f MB (%d gün saklanır)".format(
            used, st.availableBytes / 1e9, dbBytes / 1e6, arch / 1e6, settings.retentionDays)
        if (e != null) {
            Thread {
                val logs = try { e.repo.logs(8) } catch (ex: Exception) { emptyList() }
                val f = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                val txt = logs.joinToString("\n") { "${f.format(Date(it.first))} ${it.second}" }
                runOnUiThread { logTv.text = txt }
            }.start()
        }
    }
}
