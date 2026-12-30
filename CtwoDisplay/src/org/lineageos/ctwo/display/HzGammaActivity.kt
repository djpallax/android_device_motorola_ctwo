/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.ctwo.display

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Developer options: tone and color calibration of each refresh rate. The samples stay
 * in view while the sliders scroll, and open in full screen with a tap.
 */
class HzGammaActivity : Activity() {
    private enum class Mode { AUTO, ALTERNATE, FIRST, SECOND }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var status: TextView
    private lateinit var strengthLabel: TextView
    private lateinit var pairLabel: TextView
    private lateinit var samples: LinearLayout
    private lateinit var modes: LinearLayout
    private lateinit var tuning: LinearLayout
    private var full: FrameLayout? = null
    private var mode = Mode.AUTO
    private var phase = false
    private var pair = 0
    private var hue = 0

    /** Adjustment offered in full screen: the last one that was touched. */
    private var current = 60 to HzGamma.Tune.DARK

    private val alternate = object : Runnable {
        override fun run() {
            phase = !phase
            requestRate(if (phase) PAIRS[pair].first else PAIRS[pair].second)
            handler.postDelayed(this, PERIOD_MS)
        }
    }

    /** Keeps frames coming, or the system goes to 60 Hz after half a second. */
    private val redraw = object : Runnable {
        override fun run() {
            if (mode == Mode.AUTO) return
            (full ?: samples).invalidate()
            root.postOnAnimation(this)
        }
    }

    private val applyTune = Runnable { HzGamma.apply(this) }

    private val refresh = object : Runnable {
        override fun run() {
            showState()
            handler.postDelayed(this, 500)
        }
    }

    private val closeFull = OnBackInvokedCallback { hideFull() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(buildUi())
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        RefreshCap.lift(this)
        handler.post(refresh)
        applyMode()
    }

    override fun onPause() {
        super.onPause()
        HzGamma.apply(this)
        handler.removeCallbacksAndMessages(null)
        root.removeCallbacks(redraw)
        requestRate(0)
        RefreshCap.restore(this)
    }

    // ---- widgets ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun label(s: String, size: Float = 15f, dim: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        alpha = if (dim) 0.75f else 1f
        setTextColor(Color.WHITE)
        setPadding(0, dp(8), 0, dp(4))
    }

    private fun heading(s: String) = label(s, 18f).apply {
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(20), 0, dp(4))
    }

    private fun toggle(s: String, on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
        text = s
        textSize = 16f
        isChecked = on
        setTextColor(Color.WHITE)
        setPadding(0, dp(12), 0, dp(12))
        setOnCheckedChangeListener { _, v -> change(v) }
    }

    private fun slider(max: Int, value: Int, live: (Int) -> Unit, done: (Int) -> Unit) =
        SeekBar(this).apply {
            this.max = max
            progress = value
            setPadding(dp(8), dp(10), dp(8), dp(10))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) live(p)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) = done(sb.progress)
            })
        }

    /** A row of buttons, one of them selected. */
    private fun fillChoices(row: LinearLayout, names: List<String>, selected: Int, pick: (Int) -> Unit) {
        row.removeAllViews()
        for ((i, name) in names.withIndex()) {
            row.addView(Button(this).apply {
                text = name
                textSize = 13f
                isAllCaps = false
                isSelected = i == selected
                alpha = if (i == selected) 1f else 0.5f
                setPadding(dp(2), 0, dp(2), 0)
                setOnClickListener { pick(i) }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
    }

    // ---- layout ----

    private fun buildUi(): View {
        val ok = HzGamma.supported()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(48))
        }
        col.addView(label(getString(R.string.hz_title), 22f))
        col.addView(label(getString(R.string.hz_about), 14f, true))
        status = label("", 15f)
        col.addView(status)
        col.addView(toggle(getString(R.string.hz_enable), HzGamma.enabled(this)) {
            HzGamma.setEnabled(this, it)
            showState()
        }.apply { isEnabled = ok })
        strengthLabel = label("")
        col.addView(strengthLabel)
        col.addView(slider(HzGamma.MAX_STRENGTH / STEP, HzGamma.strength(this) / STEP,
            { showStrength(it * STEP) },
            { HzGamma.setStrength(this, it * STEP); showStrength(it * STEP) }
        ).apply { isEnabled = ok })
        showStrength(HzGamma.strength(this))
        col.addView(label(getString(R.string.hz_strength_note), 13f, true))

        col.addView(heading(getString(R.string.hz_test)))
        pairLabel = label("")
        col.addView(pairLabel)
        modes = LinearLayout(this)
        tuning = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(slider(PAIRS.size - 1, 0, { pair = it; showPair() }, {
            current = PAIRS[pair].second to current.second
            showTuning()
            applyMode()
        }))
        showPair()
        col.addView(modes)
        showModes()
        col.addView(toggle(getString(R.string.hz_max_brightness), false) { on ->
            window.attributes = window.attributes.apply {
                screenBrightness = if (on) 1f
                    else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        })
        col.addView(Button(this).apply {
            text = getString(R.string.hz_pattern)
            isAllCaps = false
            setOnClickListener { showFull(PatternView(this@HzGammaActivity)) }
        })

        col.addView(tuning)
        showTuning()
        col.addView(label(getString(R.string.hz_tune_note), 13f, true))
        col.addView(Button(this).apply {
            text = getString(R.string.hz_tune_reset)
            isAllCaps = false
            isEnabled = ok
            setOnClickListener {
                HzGamma.resetTune(this@HzGammaActivity)
                showTuning()
            }
        })

        samples = LinearLayout(this)
        val hues = LinearLayout(this)
        fun showHues() {
            fillChoices(hues, resources.getStringArray(R.array.hz_hues).toList(), hue) {
                hue = it
                showHues()
                showSamples()
            }
        }
        showHues()
        showSamples()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(samples, LinearLayout.LayoutParams(MATCH_PARENT, dp(120)))
            addView(hues)
            addView(ScrollView(this@HzGammaActivity).apply { addView(col) })
        }
    }

    private fun sample(level: Int) = when (hue) {
        1 -> Color.rgb(level, 0, 0)
        2 -> Color.rgb(0, level, 0)
        3 -> Color.rgb(0, 0, level)
        4 -> Color.rgb(level, level * 172 / 224, level * 140 / 224)
        else -> Color.rgb(level, level, level)
    }

    private fun showSamples() {
        samples.removeAllViews()
        for ((i, level) in LEVELS.withIndex()) {
            samples.addView(TextView(this).apply {
                text = level.toString()
                gravity = Gravity.CENTER or Gravity.BOTTOM
                setTextColor(if (level < 90) Color.rgb(110, 110, 110) else Color.BLACK)
                setBackgroundColor(sample(level))
                setOnClickListener { showSample(i) }
            }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }
    }

    private fun tuneName(rate: Int, tune: HzGamma.Tune): String {
        val names = resources.getStringArray(R.array.hz_tunes)
        val value = String.format(Locale.getDefault(), "%+.1f", HzGamma.tune(this, rate, tune) / 2f)
        return getString(R.string.hz_tune, rate, names[tune.ordinal], value)
    }

    /** Label and slider of one adjustment. */
    private fun tuneViews(rate: Int, tune: HzGamma.Tune): Pair<TextView, SeekBar> {
        val text = label(tuneName(rate, tune))
        if (tune.channel >= 0) text.setTextColor(TINTS[tune.channel])
        val set = { p: Int ->
            current = rate to tune
            HzGamma.setTune(this, rate, tune, p - HzGamma.MAX_TUNE)
            text.text = tuneName(rate, tune)
            handler.removeCallbacks(applyTune)
            handler.postDelayed(applyTune, TUNE_DELAY_MS)
            Unit
        }
        val bar = slider(2 * HzGamma.MAX_TUNE, HzGamma.tune(this, rate, tune) + HzGamma.MAX_TUNE,
            set, set)
        bar.isEnabled = HzGamma.supported()
        return text to bar
    }

    /** Fine adjustment of the two rates being compared. */
    private fun showTuning() {
        tuning.removeAllViews()
        for (rate in listOf(PAIRS[pair].first, PAIRS[pair].second)) {
            tuning.addView(heading(getString(R.string.hz_tune_rate, rate)))
            for (tune in HzGamma.Tune.entries) {
                val (text, bar) = tuneViews(rate, tune)
                tuning.addView(text)
                tuning.addView(bar)
            }
        }
    }

    private fun showStrength(v: Int) {
        strengthLabel.text = getString(R.string.hz_strength, v)
    }

    private fun showPair() {
        pairLabel.text = getString(R.string.hz_pair, PAIRS[pair].first, PAIRS[pair].second)
        showModes()
    }

    private fun showModes() {
        val names = listOf(getString(R.string.hz_mode_auto), getString(R.string.hz_mode_alternate),
            "${PAIRS[pair].first} Hz", "${PAIRS[pair].second} Hz")
        fillChoices(modes, names, mode.ordinal) {
            mode = Mode.entries[it]
            showModes()
            applyMode()
        }
    }

    private fun showState() {
        val s = HzGamma.state()
        status.text = if (s.isEmpty()) getString(R.string.hz_unsupported) else getString(
            R.string.hz_state,
            getString(if (s["applied"] == "1") R.string.hz_on else R.string.hz_off),
            s["rate"] ?: "?", s["backlight"] ?: "?"
        )
    }

    // ---- full screen ----

    /** One tone: the sides change it, the middle closes it. */
    private fun showSample(index: Int) {
        val view = View(this).apply { setBackgroundColor(sample(LEVELS[index])) }
        view.setOnTouchListener { v, e ->
            if (e.action == android.view.MotionEvent.ACTION_UP) {
                val third = v.width / 3f
                when {
                    e.x < third -> showSample((index + LEVELS.size - 1) % LEVELS.size)
                    e.x > 2 * third -> showSample((index + 1) % LEVELS.size)
                    else -> hideFull()
                }
            }
            true
        }
        showFull(view, getString(R.string.hz_full_hint, LEVELS[index]))
    }

    private fun showFull(content: View, hint: String = "") {
        val opened = full != null
        full?.let { root.removeView(it) }
        val f = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        f.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (hint.isEmpty()) content.setOnClickListener { hideFull() } else f.addView(fullPanel(hint),
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        root.addView(f, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        full = f
        if (opened) return
        window.insetsController?.apply {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT, closeFull)
    }

    /** The current adjustment, so it can be set while looking at the tone. */
    private fun fullPanel(hint: String): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(32))
            setBackgroundColor(Color.argb(150, 0, 0, 0))
        }
        val list = listOf(PAIRS[pair].second, PAIRS[pair].first)
            .flatMap { r -> HzGamma.Tune.entries.map { r to it } }
        fun fill() {
            panel.removeAllViews()
            val (text, bar) = tuneViews(current.first, current.second)
            text.text = getString(R.string.hz_full_tune, text.text)
            text.setOnClickListener {
                current = list[(list.indexOf(current) + 1) % list.size]
                fill()
            }
            panel.addView(text)
            panel.addView(bar)
            panel.addView(label(hint, 12f, true))
        }
        fill()
        return panel
    }

    private fun hideFull() {
        root.removeView(full ?: return)
        full = null
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(closeFull)
        window.insetsController?.show(WindowInsets.Type.systemBars())
        showTuning()
    }

    // ---- refresh rate ----

    private fun applyMode() {
        handler.removeCallbacks(alternate)
        root.removeCallbacks(redraw)
        when (mode) {
            Mode.AUTO -> requestRate(0)
            Mode.ALTERNATE -> alternate.run()
            Mode.FIRST -> requestRate(PAIRS[pair].first)
            Mode.SECOND -> requestRate(PAIRS[pair].second)
        }
        redraw.run()
    }

    private fun requestRate(rate: Int) {
        val d = display ?: return
        val id = if (rate == 0) 0
            else d.supportedModes.minByOrNull { abs(it.refreshRate - rate) }?.modeId ?: 0
        window.attributes = window.attributes.apply { preferredDisplayModeId = id }
    }

    companion object {
        private const val STEP = 5
        private const val TUNE_DELAY_MS = 60L
        private const val PERIOD_MS = 1500L
        private val LEVELS = intArrayOf(16, 24, 32, 48, 64, 96, 128, 192, 255)
        private val PAIRS = listOf(144 to 60, 144 to 90, 144 to 120, 120 to 60, 120 to 90, 90 to 60)
        private val TINTS = intArrayOf(
            Color.rgb(230, 80, 80), Color.rgb(80, 200, 100), Color.rgb(90, 140, 255))
    }
}
