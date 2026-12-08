package com.soxltakip.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.soxltakip.Settings
import com.soxltakip.service.CollectorService
import com.soxltakip.service.Watchdog
import com.soxltakip.ui.Ui.button
import com.soxltakip.ui.Ui.card
import com.soxltakip.ui.Ui.heading
import com.soxltakip.ui.Ui.input
import com.soxltakip.ui.Ui.screen
import com.soxltakip.ui.Ui.text
import com.soxltakip.ui.Ui.title
import com.soxltakip.web.PasswordHasher

/** İlk açılış: şifre, bildirim izni, pil optimizasyonu muafiyeti ve MagicOS adımları. */
class SetupActivity : Activity() {

    private lateinit var settings: Settings
    private lateinit var pw1: EditText
    private lateinit var pw2: EditText
    private lateinit var pwStatus: TextView
    private lateinit var notifStatus: TextView
    private lateinit var batteryStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        setContentView(screen {
            title("Kurulum")
            text("Uygulamanın tablette 7/24 kesintisiz çalışması için aşağıdaki adımları sırayla tamamlayın.", 15f, Ui.MUTED)

            heading("1) Dashboard şifresi")
            card {
                pwStatus = text("", 14f, Ui.MUTED)
                pw1 = input("Şifre (en az 6 karakter)", password = true)
                pw2 = input("Şifre (tekrar)", password = true)
                button("Şifreyi kaydet") { savePassword() }
            }

            heading("2) Bildirim izni")
            card {
                notifStatus = text("", 14f)
                text("Kalıcı \"Kayıt yapılıyor\" bildirimi için gerekli.", 14f, Ui.MUTED)
                button("Bildirim iznini ver") {
                    if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                    else openAppDetails()
                }
            }

            heading("3) Pil optimizasyonu muafiyeti")
            card {
                batteryStatus = text("", 14f)
                text("Android'in uygulamayı uyutmaması için \"İzin ver\" deyin.", 14f, Ui.MUTED)
                button("Pil optimizasyonunu kapat") { requestIgnoreBattery() }
            }

            heading("4) MagicOS uygulama başlatma ayarı (ÖNEMLİ)")
            card {
                text("HONOR/MagicOS, arka plandaki uygulamaları kendi kendine kapatır. Bunu engellemek için:\n\n" +
                        "1. Ayarlar → Pil → Uygulama başlatma'ya girin\n" +
                        "2. Listede \"SOXLB Takip\"i bulun\n" +
                        "3. Anahtarı kapatın (\"Otomatik yönet\" kapalı = Manuel yönet)\n" +
                        "4. Açılan pencerede ÜÇ seçeneği de açık bırakın:\n" +
                        "   • Otomatik başlatma\n" +
                        "   • İkincil başlatma\n" +
                        "   • Arka planda çalıştır\n" +
                        "5. Tamam'a dokunun.\n\n" +
                        "Ek öneriler:\n" +
                        "• Son uygulamalar ekranında uygulama kartını aşağı kaydırıp kilitleyin (kilit simgesi).\n" +
                        "• Ayarlar → Pil → Diğer ayarlar → \"Ekran kapalıyken bağlı kal\" seçeneğini açın.\n" +
                        "• Tableti şarjda tutun.", 14f)
                button("Uygulama başlatma ayarlarını aç") { openStartupManager() }
                button("Uygulama bilgisi (alternatif)", 0xFF374151.toInt()) { openAppDetails() }
            }

            heading("5) Tailscale (telefondan erişim için)")
            card {
                text("Tablete Tailscale uygulamasını kurun ve telefonla aynı hesapla giriş yapın. " +
                        "Ekran kapanınca Tailscale'in kopmaması için:\n\n" +
                        "1. Aşağıdaki düğmeyle VPN ayarlarını açın → Tailscale'in yanındaki ⚙ → \"Her zaman açık VPN\" seçeneğini AÇIN.\n" +
                        "2. Tailscale için de pil optimizasyonunu kapatın.\n" +
                        "3. Ayarlar → Pil → Uygulama başlatma → Tailscale → Manuel yönet (üç seçenek açık).\n" +
                        "4. Tailscale yönetim panelinde (login.tailscale.com → Machines) tabletin menüsünden \"Disable key expiry\" seçin; yoksa birkaç ayda bir oturum düşer.\n\n" +
                        "Telefondan http://<tablet-tailscale-adı>:${settings.port} adresiyle dashboard'a erişin. " +
                        "Tailscale koparsa bu uygulama otomatik yeniden bağlanma isteği gönderir.", 14f)
                button("VPN ayarlarını aç") {
                    try { startActivity(Intent(AndroidSettings.ACTION_VPN_SETTINGS)) } catch (_: Exception) { toast("Ayarlar → Diğer bağlantılar → VPN yolunu izleyin") }
                }
            }

            button("Bitti — kaydı başlat", Ui.GREEN) { finishSetup() }
        })
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (::pwStatus.isInitialized) refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun refresh() {
        pwStatus.text = if (settings.pwHash != null) "✓ Şifre belirlendi (değiştirmek için yenisini girin)" else "Henüz şifre yok"
        pwStatus.setTextColor(if (settings.pwHash != null) Ui.GREEN else Ui.YELLOW)
        val notifOk = Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        notifStatus.text = if (notifOk) "✓ İzin verildi" else "✗ İzin verilmedi"
        notifStatus.setTextColor(if (notifOk) Ui.GREEN else Ui.YELLOW)
        val pm = getSystemService(PowerManager::class.java)
        val batOk = pm.isIgnoringBatteryOptimizations(packageName)
        batteryStatus.text = if (batOk) "✓ Muaf" else "✗ Optimizasyon açık"
        batteryStatus.setTextColor(if (batOk) Ui.GREEN else Ui.YELLOW)
    }

    private fun savePassword() {
        val a = pw1.text.toString()
        val b = pw2.text.toString()
        when {
            a.length < 6 -> toast("Şifre en az 6 karakter olmalı")
            a != b -> toast("Şifreler aynı değil")
            else -> {
                settings.pwHash = PasswordHasher.hash(a)
                settings.saveSessions(emptyMap())
                CollectorService.engine?.auth?.clearAll()
                pw1.setText(""); pw2.setText("")
                toast("Şifre kaydedildi")
                refresh()
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBattery() {
        try {
            startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            try { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { openAppDetails() }
        }
    }

    private fun openStartupManager() {
        val candidates = listOf(
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")
        )
        for (c in candidates) {
            try {
                startActivity(Intent().setComponent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {}
        }
        toast("Doğrudan açılamadı. Ayarlar → Pil → Uygulama başlatma yolunu elle izleyin.")
        try { startActivity(Intent(AndroidSettings.ACTION_SETTINGS)) } catch (_: Exception) {}
    }

    private fun openAppDetails() {
        try {
            startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {}
    }

    private fun finishSetup() {
        if (settings.pwHash == null) { toast("Önce dashboard şifresini belirleyin"); return }
        settings.setupDone = true
        Watchdog.schedule(this)
        CollectorService.start(this)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
