/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.ctwo.display

import android.content.Context
import android.provider.Settings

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
