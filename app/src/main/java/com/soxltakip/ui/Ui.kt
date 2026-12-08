package com.soxltakip.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface

/** XML kullanmadan sade, koyu temalı ekran bileşenleri. */
object Ui {
    const val BG = 0xFF0F1419.toInt()
    const val CARD = 0xFF1A222C.toInt()
    const val TEXT = 0xFFE6EDF3.toInt()
    const val MUTED = 0xFF8B98A5.toInt()
    const val ACCENT = 0xFF3B82F6.toInt()
    const val GREEN = 0xFF22C55E.toInt()
    const val RED = 0xFFEF4444.toInt()
    const val YELLOW = 0xFFEAB308.toInt()

    fun Activity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun Activity.screen(build: LinearLayout.() -> Unit): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(24))
            build()
        }
        return ScrollView(this).apply {
            setBackgroundColor(BG)
            addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            isFillViewport = true
        }
    }

    fun LinearLayout.title(text: String): TextView = TextView(context).apply {
        this.text = text; setTextColor(TEXT); textSize = 24f; typeface = Typeface.DEFAULT_BOLD
        setPadding(0, 0, 0, 16)
    }.also { addView(it) }

    fun LinearLayout.heading(text: String): TextView = TextView(context).apply {
        this.text = text; setTextColor(TEXT); textSize = 17f; typeface = Typeface.DEFAULT_BOLD
        setPadding(0, 28, 0, 8)
    }.also { addView(it) }

    fun LinearLayout.text(text: String = "", size: Float = 15f, color: Int = TEXT, mono: Boolean = false): TextView =
        TextView(context).apply {
            this.text = text; setTextColor(color); textSize = size
            if (mono) typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.25f)
            setTextIsSelectable(true)
        }.also { addView(it) }

    fun LinearLayout.card(build: LinearLayout.() -> Unit): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { setColor(CARD); cornerRadius = 24f }
        setPadding(36, 28, 36, 28)
        build()
    }.also {
        addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 20 })
    }

    fun LinearLayout.button(text: String, color: Int = ACCENT, onClick: (View) -> Unit): Button = Button(context).apply {
        this.text = text; isAllCaps = false; textSize = 16f; setTextColor(Color.WHITE)
        background = GradientDrawable().apply { setColor(color); cornerRadius = 20f }
        gravity = Gravity.CENTER
        setPadding(24, 28, 24, 28)
        setOnClickListener(onClick)
    }.also {
        addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 20 })
    }

    fun LinearLayout.input(hint: String, value: String = "", password: Boolean = false, number: Boolean = false): EditText =
        EditText(context).apply {
            this.hint = hint; setText(value); setTextColor(TEXT); setHintTextColor(MUTED); textSize = 16f
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                number -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            }
            background = GradientDrawable().apply { setColor(0xFF0B1016.toInt()); cornerRadius = 16f; setStroke(2, 0xFF2D3A48.toInt()) }
            setPadding(28, 24, 28, 24)
        }.also {
            addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 12 })
        }

    /** Tailscale arayüzünün IPv4 adresi (100.64.0.0/10 aralığı). */
    fun tailscaleIp(): String? = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { ni ->
            if (!ni.isUp) emptyList() else ni.inetAddresses.toList()
        }.filterIsInstance<Inet4Address>().firstOrNull { a ->
            val b = a.address
            (b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 64
        }?.hostAddress
    } catch (e: Exception) { null }

    /** Yerel ağ (Wi-Fi) IPv4 adresi. */
    fun lanIp(): String? = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
            .map { it.hostAddress }.firstOrNull { it != null && (it.startsWith("192.168.") || it.startsWith("10.") || it.startsWith("172.")) }
    } catch (e: Exception) { null }
}
