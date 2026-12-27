/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.ctwo.display

import android.content.Context
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import lineageos.hardware.LineageHardwareManager
import kotlin.math.roundToInt

/**
 * Per refresh rate RGB gains. The active display mode is watched and its gains are
 * written to LineageHardwareManager display color calibration, which LineageOS turns
 * into a DisplayTransformManager color matrix (it stacks with night light).
 */
object Calibration {
    private const val TAG = "CtwoDisplay"
    private const val PREFS = "calibration"
    const val KEY_ENABLED = "enabled"

    /** Refresh rates of the ctwo panel (DSI modes 0..3). */
    val RATES = intArrayOf(144, 120, 90, 60)
    val CHANNELS = arrayOf("r", "g", "b")
    const val MIN_GAIN = 0.80f
    const val MAX_GAIN = 1.00f

    private val handler = Handler(Looper.getMainLooper())
    private var prefs: SharedPreferences? = null
    private var hw: LineageHardwareManager? = null
    private var dm: DisplayManager? = null
    private var lastApplied: IntArray? = null
    var listener: ((Int) -> Unit)? = null

    fun init(context: Context) {
        if (prefs != null) return
        val ctx = context.createDeviceProtectedStorageContext()
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        hw = runCatching { LineageHardwareManager.getInstance(context) }.getOrNull()
        dm = context.getSystemService(DisplayManager::class.java)
        dm?.registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) apply()
            }
        }, handler)
        apply()
    }

    fun supported(): Boolean =
        hw?.isSupported(LineageHardwareManager.FEATURE_DISPLAY_COLOR_CALIBRATION) == true

    fun currentRate(): Int {
        val d = dm?.getDisplay(Display.DEFAULT_DISPLAY) ?: return 0
        return d.mode.refreshRate.roundToInt()
    }

    fun enabled(): Boolean = prefs?.getBoolean(KEY_ENABLED, true) ?: true

    fun setEnabled(on: Boolean) {
        prefs?.edit()?.putBoolean(KEY_ENABLED, on)?.apply()
        apply(force = true)
    }

    fun gain(rate: Int, ch: Int): Float =
        prefs?.getFloat("g_${rate}_${CHANNELS[ch]}", 1f) ?: 1f

    fun setGain(rate: Int, ch: Int, value: Float) {
        prefs?.edit()?.putFloat("g_${rate}_${CHANNELS[ch]}",
            value.coerceIn(MIN_GAIN, MAX_GAIN))?.apply()
        apply(force = true)
    }

    fun reset(rate: Int) {
        val e = prefs?.edit() ?: return
        for (c in CHANNELS) e.remove("g_${rate}_$c")
        e.apply()
        apply(force = true)
    }

    fun copyToAll(rate: Int) {
        val e = prefs?.edit() ?: return
        for (r in RATES) for (c in CHANNELS.indices) {
            e.putFloat("g_${r}_${CHANNELS[c]}", gain(rate, c))
        }
        e.apply()
        apply(force = true)
    }

    /** Writes the gains of the active mode (identity when disabled or unknown rate). */
    fun apply(force: Boolean = false) {
        val h = hw ?: return
        if (!supported()) return
        val rate = currentRate()
        val max = h.displayColorCalibrationMax.takeIf { it > 0 } ?: 255
        val rgb = IntArray(3) { c ->
            val g = if (enabled() && rate in RATES) gain(rate, c) else 1f
            (g * max).roundToInt()
        }
        if (force || lastApplied == null || !rgb.contentEquals(lastApplied)) {
            if (h.setDisplayColorCalibration(rgb)) {
                lastApplied = rgb
                Log.d(TAG, "rate=$rate calibration=${rgb.joinToString()} / $max")
            } else {
                Log.w(TAG, "setDisplayColorCalibration failed")
            }
        }
        listener?.invoke(rate)
    }

    /** LiveDisplay may rewrite the calibration around screen on: re-apply ours after it. */
    fun reapplySoon() {
        handler.postDelayed({ apply(force = true) }, 300)
        handler.postDelayed({ apply(force = true) }, 1500)
    }
}
