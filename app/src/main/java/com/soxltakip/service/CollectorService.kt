package com.soxltakip.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.soxltakip.R
import com.soxltakip.Settings
import com.soxltakip.ui.MainActivity

/**
 * 7/24 çalışan ön plan servisi: kalıcı bildirim, PARTIAL_WAKE_LOCK, yüksek performanslı WifiLock.
 */
class CollectorService : Service() {

    companion object {
        const val CHANNEL = "kayit"
        const val NOTIF_ID = 42
        const val ACTION_STOP = "com.soxltakip.STOP"

        @Volatile var running = false
            private set
        @Volatile var engine: Engine? = null
            private set

        fun start(ctx: Context) {
            Settings(ctx).desiredRunning = true
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, CollectorService::class.java))
            } catch (e: Exception) {
                Log.e("SoxlTakip", "Servis başlatılamadı", e)
            }
        }

        fun stop(ctx: Context) {
            Settings(ctx).desiredRunning = false
            ctx.startService(Intent(ctx, CollectorService::class.java).setAction(ACTION_STOP))
        }

        fun createChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Kayıt durumu", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Veri kaydı devam ederken gösterilen kalıcı bildirim"
                setShowBadge(false)
            })
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val updater = object : Runnable {
        override fun run() {
            updateNotification()
            handler.postDelayed(this, 5_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        createChannel(this)
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification("Başlatılıyor…"),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        running = true

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "soxltakip:kayit").apply {
            setReferenceCounted(false); acquire()
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "soxltakip:wifi").apply {
            setReferenceCounted(false); acquire()
        }

        try {
            engine = Engine(applicationContext, Settings(this)).also { it.start() }
        } catch (e: Exception) {
            Log.e("SoxlTakip", "Motor başlatılamadı", e)
        }
        handler.postDelayed(updater, 2_000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Settings(this).desiredRunning = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(updater)
        val e = engine
        engine = null
        // Motoru arka planda durdur (son yazmalar diske aktarılır)
        Thread { try { e?.stop() } catch (_: Exception) {} }.start()
        try { wakeLock?.release() } catch (_: Exception) {}
        try { wifiLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, CollectorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("SOXLB Takip")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Durdur", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun updateNotification() {
        val e = engine ?: return
        val s = e.collector.state
        val age = if (s.lastMsgMs > 0) (System.currentTimeMillis() - s.lastMsgMs) / 1000 else -1
        val ageTxt = if (age < 0) "—" else "$age sn önce"
        var conn = when {
            !s.connected -> " · BAĞLANTI YOK"
            !s.bookSynced -> " · defter senkronlanıyor"
            else -> ""
        }
        if (e.extras.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val ok = e.markets.count { val m = it.collector.state; m.connected && m.bookSynced && now - m.lastMsgMs < 10_000 }
            conn += " · $ok/${e.markets.size} sembol"
        }
        if (!e.tailscale.connected) conn += " · Tailscale KAPALI"
        val text = "Kayıt yapılıyor · son veri: $ageTxt · bugünkü kayıt: ${s.recordsToday}$conn"
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }
}
