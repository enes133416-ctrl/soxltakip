package com.soxltakip.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.soxltakip.Settings
import java.util.concurrent.TimeUnit

/** Cihaz açılınca (veya uygulama güncellenince) kayıt açıksa servisi başlatır. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val s = Settings(context)
        Log.i("SoxlTakip", "Açılış alıcısı: ${intent.action}")
        if (s.desiredRunning && s.setupDone) CollectorService.start(context)
        Watchdog.schedule(context)
    }
}

/** 15 dakikada bir: servis ölmüşse yeniden başlat. */
class WatchdogWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val s = Settings(applicationContext)
        if (s.desiredRunning && s.setupDone && !CollectorService.running) {
            Log.w("SoxlTakip", "Bekçi: servis çalışmıyor, yeniden başlatılıyor")
            CollectorService.start(applicationContext)
        }
        return Result.success()
    }
}

object Watchdog {
    fun schedule(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<WatchdogWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("bekci", ExistingPeriodicWorkPolicy.KEEP, req)
    }
}
