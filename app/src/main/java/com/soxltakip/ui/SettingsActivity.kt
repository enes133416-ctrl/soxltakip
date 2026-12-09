package com.soxltakip.ui

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import android.widget.Toast
import com.soxltakip.Settings
import com.soxltakip.service.CollectorService
import com.soxltakip.ui.Ui.button
import com.soxltakip.ui.Ui.card
import com.soxltakip.ui.Ui.heading
import com.soxltakip.ui.Ui.input
import com.soxltakip.ui.Ui.screen
import com.soxltakip.ui.Ui.text
import com.soxltakip.ui.Ui.title

class SettingsActivity : Activity() {

    private lateinit var s: Settings
    private lateinit var sym: EditText
    private lateinit var btc: EditText
    private lateinit var extras: EditText
    private lateinit var band: EditText
    private lateinit var minLv: EditText
    private lateinit var wallMul: EditText
    private lateinit var wallUsdt: EditText
    private lateinit var retention: EditText
    private lateinit var port: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        s = Settings(this)
        setContentView(screen {
            title("Ayarlar")
            text("Kaydettiğinizde kayıt servisi yeniden başlatılır. Sembol değişirse veriler ayrı bir veritabanına yazılır.", 14f, Ui.MUTED)
            heading("Semboller")
            card {
                text("Ana sembol (spot)", 13f, Ui.MUTED); sym = input("SOXLBUSDT", s.symbol)
                text("Karşılaştırma sembolü", 13f, Ui.MUTED); btc = input("BTCUSDT", s.btcSymbol)
                text("Ek semboller (virgülle ayırın, en fazla ${Settings.MAX_EXTRAS}). Her biri emir defteri, işlemler ve mumlarıyla tam kaydedilir.", 13f, Ui.MUTED)
                extras = input(Settings.DEFAULT_EXTRAS, s.extraSymbols.joinToString(", "))
            }
            heading("Emir defteri kaydı")
            card {
                text("Kaydedilecek bant: orta fiyatın ± yüzde kaçı", 13f, Ui.MUTED); band = input("2", fmt(s.bandPct), number = true)
                text("Her tarafta en az kaç seviye", 13f, Ui.MUTED); minLv = input("100", s.minLevels.toString(), number = true)
            }
            heading("Emir duvarı eşiği")
            card {
                text("Banttaki medyan seviye miktarının kaç katı", 13f, Ui.MUTED); wallMul = input("5", fmt(s.wallMultiple), number = true)
                text("En az USDT değeri", 13f, Ui.MUTED); wallUsdt = input("5000", fmt(s.wallMinUsdt), number = true)
            }
            heading("Depolama ve sunucu")
            card {
                text("Ham snapshot arşivi saklama süresi (gün)", 13f, Ui.MUTED); retention = input("30", s.retentionDays.toString(), number = true)
                text("Web sunucusu portu", 13f, Ui.MUTED); port = input("8000", s.port.toString(), number = true)
            }
            button("Kaydet ve yeniden başlat", Ui.GREEN) { save() }
        })
    }

    private fun fmt(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    private fun num(e: EditText): Double? = e.text.toString().replace(',', '.').trim().toDoubleOrNull()

    private fun save() {
        val symbol = sym.text.toString().trim().uppercase()
        val btcSym = btc.text.toString().trim().uppercase()
        val b = num(band); val ml = num(minLv); val wm = num(wallMul); val wu = num(wallUsdt); val rd = num(retention); val pt = num(port)
        if (!Regex("[A-Z0-9]{5,20}").matches(symbol) || !Regex("[A-Z0-9]{5,20}").matches(btcSym)) { toast("Sembol geçersiz"); return }
        if (b == null || b <= 0 || b > 20) { toast("Bant 0–20 arası olmalı"); return }
        if (ml == null || ml < 1 || ml > 5000) { toast("Seviye sayısı 1–5000 olmalı"); return }
        if (wm == null || wm < 1) { toast("Duvar katı en az 1 olmalı"); return }
        if (wu == null || wu < 0) { toast("USDT eşiği geçersiz"); return }
        if (rd == null || rd < 1) { toast("Saklama süresi en az 1 gün"); return }
        if (pt == null || pt < 1024 || pt > 65535) { toast("Port 1024–65535 olmalı"); return }
        val ex = Settings.parseSymbols(extras.text.toString()).filter { it != symbol && it != btcSym }
        s.symbol = symbol; s.btcSymbol = btcSym; s.extraSymbols = ex; s.bandPct = b; s.minLevels = ml.toInt()
        s.wallMultiple = wm; s.wallMinUsdt = wu; s.retentionDays = rd.toInt(); s.port = pt.toInt()
        toast("Kaydedildi")
        if (CollectorService.running) {
            CollectorService.stop(this)
            Handler(Looper.getMainLooper()).postDelayed({ CollectorService.start(applicationContext) }, 2_500)
        }
        finish()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
}
