/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.ctwo.display

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Calibration screen: full brightness, a test pattern, a forced test refresh rate
 * (optionally alternating with a second one for A/B comparison) and the RGB gains
 * of each mode, applied live.
 */
class CalibrationActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())

    /** Test rate choices: 0 = automatic (no request). */
    private val testRates = intArrayOf(0, 60, 90, 120, 144)

    private lateinit var status: TextView
    private lateinit var testLabel: TextView
    private lateinit var altLabel: TextView
    private lateinit var editLabel: TextView
    private val gainBars = arrayOfNulls<SeekBar>(3)
    private val gainLabels = arrayOfNulls<TextView>(3)

    private var testRate = 0
    private var altRate = 0
    private var alternating = false
    private var altPhase = false
    private var followEdit = true
    private var editRate = Calibration.RATES[0]
    private var settingGains = false

    private val altTick = object : Runnable {
        override fun run() {
            if (!alternating) return
            altPhase = !altPhase
            requestRate(if (altPhase) altRate else testRate)
            handler.postDelayed(this, ALT_PERIOD_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Calibration.init(this)
        window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildUi())
        setBrightnessMax(true)
    }

    override fun onResume() {
        super.onResume()
        RefreshCap.lift(this)
        Calibration.listener = { rate -> showStatus(rate) }
        showStatus(Calibration.currentRate())
        applyTestRate()
    }

    override fun onPause() {
        super.onPause()
        stopAlternating()
        requestRate(0)
        Calibration.listener = null
        RefreshCap.restore(this)
    }

    // ---- UI ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun title(s: String) = TextView(this).apply {
        text = s
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun note(s: String) = TextView(this).apply {
        text = s
        textSize = 13f
        alpha = 0.75f
    }

    private fun slider(max: Int, value: Int, onChange: (Int) -> Unit) = SeekBar(this).apply {
        this.max = max
        progress = value
        setPadding(dp(8), dp(10), dp(8), dp(10))
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) onChange(p)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
    }

    private fun switch(label: String, on: Boolean, onChange: (Boolean) -> Unit) =
        Switch(this).apply {
            text = label
            isChecked = on
            textSize = 15f
            setPadding(0, dp(6), 0, dp(6))
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }

    private fun rateName(r: Int) = if (r == 0) "Automática" else "$r Hz"

    private fun buildUi(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(48))
        }
        status = TextView(this).apply {
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }
        col.addView(status)
        if (!Calibration.supported()) {
            col.addView(note("Este sistema no expone la calibración de color de LineageOS: " +
                "los sliders de corrección no van a tener efecto."))
        }
        col.addView(switch("Brillo al máximo", true) { setBrightnessMax(it) })
        col.addView(note("Con brillo bajo y poca luz el sistema fija 90 Hz; " +
            "al máximo se evita esa zona."))

        col.addView(PatternView(this).apply { setPadding(0, dp(8), 0, dp(8)) })

        // Test refresh rate
        col.addView(title("Frecuencia de prueba"))
        testLabel = TextView(this).apply { textSize = 15f }
        col.addView(testLabel)
        col.addView(slider(testRates.size - 1, 0) {
            testRate = testRates[it]
            applyTestRate()
        })
        col.addView(switch("Alternar cada ${ALT_PERIOD_MS / 1000} s con otra frecuencia", false) {
            alternating = it
            applyTestRate()
        })
        altLabel = TextView(this).apply { textSize = 15f }
        col.addView(altLabel)
        col.addView(slider(testRates.size - 2, 0) {
            altRate = testRates[it + 1]
            applyTestRate()
        })
        altRate = testRates[1]

        // Calibration
        col.addView(title("Calibración por frecuencia"))
        col.addView(switch("Aplicar corrección", Calibration.enabled()) {
            Calibration.setEnabled(it)
        })
        col.addView(switch("Fijar la frecuencia del modo que edito", true) {
            followEdit = it
            applyTestRate()
        })
        editLabel = TextView(this).apply { textSize = 15f; typeface = Typeface.DEFAULT_BOLD }
        col.addView(editLabel)
        col.addView(slider(Calibration.RATES.size - 1, 0) {
            editRate = Calibration.RATES[it]
            loadGains()
            applyTestRate()
        })
        val tints = intArrayOf(Color.rgb(230, 80, 80), Color.rgb(80, 200, 100), Color.rgb(90, 140, 255))
        for (c in 0..2) {
            val lbl = TextView(this).apply { textSize = 15f; setTextColor(tints[c]) }
            gainLabels[c] = lbl
            col.addView(lbl)
            val bar = slider(GAIN_STEPS, GAIN_STEPS) { p ->
                if (!settingGains) {
                    Calibration.setGain(editRate, c, toGain(p))
                    showGain(c, toGain(p))
                }
            }
            gainBars[c] = bar
            col.addView(bar)
        }
        col.addView(note("1,000 = sin cambio. Bajá los tres por igual para oscurecer un modo " +
            "que se ve más claro, o uno solo para corregir un tinte."))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Button(this).apply {
            text = "Restablecer modo"
            setOnClickListener { Calibration.reset(editRate); loadGains() }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(Button(this).apply {
            text = "Copiar a todos"
            setOnClickListener { Calibration.copyToAll(editRate) }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(buttons)
        col.addView(note("La corrección se aplica al detectar el cambio de modo, así que puede " +
            "verse un parpadeo de uno o dos cuadros en cada cambio."))

        loadGains()
        updateLabels()
        return ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(col)
        }
    }

    private fun toGain(p: Int) =
        Calibration.MIN_GAIN + (Calibration.MAX_GAIN - Calibration.MIN_GAIN) * p / GAIN_STEPS

    private fun toProgress(g: Float) =
        ((g - Calibration.MIN_GAIN) / (Calibration.MAX_GAIN - Calibration.MIN_GAIN) * GAIN_STEPS)
            .roundToInt()

    private fun showGain(c: Int, g: Float) {
        val names = arrayOf("Rojo", "Verde", "Azul")
        gainLabels[c]?.text = "%s  %.3f".format(names[c], g)
    }

    private fun loadGains() {
        settingGains = true
        for (c in 0..2) {
            val g = Calibration.gain(editRate, c)
            gainBars[c]?.progress = toProgress(g)
            showGain(c, g)
        }
        settingGains = false
        updateLabels()
    }

    private fun updateLabels() {
        testLabel.text = "Fija: ${rateName(testRate)}"
        altLabel.text = "Alternar con: ${rateName(altRate)}"
        editLabel.text = "Modo que edito: $editRate Hz"
    }

    private fun showStatus(rate: Int) {
        if (!::status.isInitialized) return
        val g = (0..2).map { Calibration.gain(rate, it) }
        status.text = "Ahora: $rate Hz   ·   R %.3f  G %.3f  B %.3f".format(g[0], g[1], g[2])
    }

    // ---- behaviour ----

    private fun setBrightnessMax(on: Boolean) {
        window.attributes = window.attributes.apply {
            screenBrightness = if (on) 1f
                else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    private fun applyTestRate() {
        updateLabels()
        stopAlternating()
        val base = if (followEdit) editRate else testRate
        if (alternating && base != 0) {
            altPhase = false
            requestRate(base)
            handler.postDelayed(altTick, ALT_PERIOD_MS)
        } else {
            requestRate(base)
        }
    }

    private fun stopAlternating() {
        handler.removeCallbacks(altTick)
    }

    /** Asks for the display mode with this refresh rate for our window (0 = no request). */
    private fun requestRate(rate: Int) {
        val d = display ?: return
        val cur = d.mode
        val id = if (rate == 0) 0 else d.supportedModes
            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .minByOrNull { abs(it.refreshRate - rate) }?.modeId ?: 0
        window.attributes = window.attributes.apply { preferredDisplayModeId = id }
    }

    companion object {
        private const val GAIN_STEPS = 200 // 0.001 per step
        private const val ALT_PERIOD_MS = 2000L
    }
}

/**
 * The user peak refresh rate setting caps app requests (it is 120 Hz by default here),
 * so it is lifted while the calibration screen is open and restored afterwards, also
 * at the next start if the process died in between.
 */
object RefreshCap {
    private const val PEAK = "peak_refresh_rate"
    private const val MIN = "min_refresh_rate"
    private const val PREFS = "refresh_cap"

    private fun prefs(ctx: Context) = ctx.createDeviceProtectedStorageContext()
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun lift(ctx: Context) {
        val cr = ctx.contentResolver
        val p = prefs(ctx)
        if (!p.getBoolean("saved", false)) {
            p.edit()
                .putString(PEAK, Settings.System.getString(cr, PEAK))
                .putString(MIN, Settings.System.getString(cr, MIN))
                .putBoolean("saved", true)
                .commit()
        }
        Settings.System.putFloat(cr, PEAK, Float.POSITIVE_INFINITY)
        Settings.System.putFloat(cr, MIN, 0f)
    }

    fun restore(ctx: Context) {
        val p = prefs(ctx)
        if (!p.getBoolean("saved", false)) return
        val cr = ctx.contentResolver
        Settings.System.putString(cr, PEAK, p.getString(PEAK, null))
        Settings.System.putString(cr, MIN, p.getString(MIN, null))
        p.edit().clear().commit()
    }
}
