package com.soxltakip.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.soxltakip.ui.Ui

/**
 * Tailscale durumunu izler. Bağlantı gerçekten yoksa (ne 100.64/10 adresi ne de
 * herhangi bir VPN ağı) Tailscale'e nazikçe yeniden bağlanma isteği gönderir.
 *
 * Önemli: VPN açıkken asla istek gönderilmez; aksi halde Tailscale tüneli
 * yeniden kurar ve telefondaki açık bağlantılar kopar. İstekler arası bekleme
 * üstel olarak artar (2 → 4 → 8 … en fazla 30 dk).
 */
class TailscaleGuard(private val ctx: Context, private val log: (String) -> Unit) {
    @Volatile var connected = true
        private set
    @Volatile var ip: String? = null
        private set
    /** IP okunamadı ama sistemde bir VPN ağı var. */
    @Volatile var vpnOnly = false
        private set

    private var missingSince = 0L
    private var lastKick = 0L
    private var kickDelay = INITIAL_DELAY
    var kicks = 0L
        private set

    private fun vpnActive(): Boolean = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        cm?.allNetworks?.any { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        } == true
    } catch (_: Exception) { false }

    /** Periyodik olarak (ör. 20 sn'de bir) çağrılır. */
    fun check() {
        val now = System.currentTimeMillis()
        val cur = Ui.tailscaleIp()
        val vpn = cur != null || vpnActive()
        ip = cur
        vpnOnly = cur == null && vpn
        if (vpn) {
            if (!connected) log("Tailscale yeniden bağlandı (${cur ?: "VPN aktif"})")
            connected = true
            missingSince = 0
            kickDelay = INITIAL_DELAY
            return
        }
        if (connected) {
            connected = false
            missingSince = now
            log("Tailscale/VPN bağlantısı yok: telefondan dashboard'a erişilemez")
        }
        // 60 sn'den uzun süredir hiç VPN yoksa, artan aralıklarla yeniden bağlanma iste
        if (now - missingSince >= 60_000 && now - lastKick >= kickDelay) {
            lastKick = now
            kicks++
            kickDelay = (kickDelay * 2).coerceAtMost(MAX_DELAY)
            try {
                ctx.sendBroadcast(Intent("com.tailscale.ipn.CONNECT_VPN")
                    .setComponent(ComponentName("com.tailscale.ipn", "com.tailscale.ipn.IPNReceiver")))
                log("Tailscale'e yeniden bağlanma isteği gönderildi (sonraki en erken ${kickDelay / 60_000} dk sonra)")
            } catch (e: Exception) {
                log("Tailscale'e istek gönderilemedi: ${e.message}")
            }
        }
    }

    companion object {
        private const val INITIAL_DELAY = 120_000L
        private const val MAX_DELAY = 30 * 60_000L
    }
}
