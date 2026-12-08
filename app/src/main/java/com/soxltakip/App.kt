package com.soxltakip

import android.app.Application
import com.soxltakip.service.CollectorService
import com.soxltakip.service.Watchdog

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CollectorService.createChannel(this)
        Watchdog.schedule(this)
        // Süreç START_STICKY ile yeniden doğduysa ve kayıt açıksa servis zaten başlayacak.
    }
}
