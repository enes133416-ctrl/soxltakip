package com.soxltakip.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.soxltakip.ui.Ui

/**
 * Tailscale bağlantısını izler. Tablette 100.64.0.0/10 adresi kaybolursa (MagicOS Tailscale'i
 * uyuttuysa) Tailscale uygulamasına "bağlan" isteği gönderir (Tailscale'in IPNReceiver'ı).
 */
class TailscaleGuard(private val ctx: Context, private val log: (String) -> Unit) {
    @Volatile var connected = true
        private set
    @Volatile var ip: String? = null
        private set
    private var missingSince = 0L
    private var lastKick = 0L
    var kicks = 0L
        private set

    /** Periyodik olarak (ör. 20 sn'de bir) çağrılır. */
    fun check() {
        val now = System.currentTimeMillis()
        val cur = Ui.tailscaleIp()
        ip = cur
        if (cur != null) {
            if (!connected) log("Tailscale yeniden bağlandı ($cur)")
            connected = true
            missingSince = 0
            return
        }
        if (connected) {
            connected = false
            missingSince = now
            log("Tailscale bağlantısı yok: telefondan dashboard'a erişilemez")
        }
        // 40 sn'den uzun süredir yoksa, en fazla 2 dakikada bir yeniden bağlanma iste
        if (now - missingSince >= 40_000 && now - lastKick >= 120_000) {
            lastKick = now
            kicks++
            try {
                ctx.sendBroadcast(Intent("com.tailscale.ipn.CONNECT_VPN")
                    .setComponent(ComponentName("com.tailscale.ipn", "com.tailscale.ipn.IPNReceiver")))
                log("Tailscale'e yeniden bağlanma isteği gönderildi")
            } catch (e: Exception) {
                log("Tailscale'e istek gönderilemedi: ${e.message}")
            }
        }
    }
}
