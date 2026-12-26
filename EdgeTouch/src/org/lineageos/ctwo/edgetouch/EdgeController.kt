/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.ctwo.edgetouch

import android.content.Context
import android.hardware.display.DisplayManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.view.Display
import java.io.File
import java.io.IOException

object EdgeController {
    private val whitespace = Regex("\\s+")
    private val node = File("/sys/devices/virtual/touchscreen/primary/edge_reject")

    const val KEY_TABLE_ENABLED = "table_enabled"
    const val KEY_TABLE_PX = "table_px"
    const val KEY_HELD_ENABLED = "held_enabled"
    const val KEY_HELD_PX = "held_px"
    const val KEY_HELD_DELAY = "held_delay_ms"
    const val MAX_WIDTH_PX = 120

    fun panelWidth(context: Context): Int? {
        val mode = context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)?.mode ?: return null
        return minOf(mode.physicalWidth, mode.physicalHeight).takeIf { it > 0 }
    }

    // The driver reports the current ABS_MT_POSITION_X maximum after the first
    // press. Never estimate the scale. Each strip can cover at most 10% of X.
    fun apply(context: Context, widthPx: Int): Boolean {
        try {
            val fields = node.bufferedReader().use { it.readLine() }
                ?.trim()?.split(whitespace) ?: return false
            if (fields.size != 3) return false
            val left = fields[0].toUIntOrNull() ?: return false
            val right = fields[1].toUIntOrNull() ?: return false
            val maxX = fields[2].toIntOrNull() ?: return false
            val px = widthPx.coerceIn(0, MAX_WIDTH_PX)
            val panel = if (px > 0) panelWidth(context) else null
            val units = if (maxX > 0 && panel != null) {
                ((px.toLong() * maxX + panel / 2) / panel)
                    .coerceAtMost(maxX.toLong() / 10).toUInt()
            } else {
                0u
            }
            if (units != left || units != right) {
                val bytes = "$units $units\n".toByteArray(Charsets.US_ASCII)
                val fd = Os.open(
                    node.path,
                    OsConstants.O_WRONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW,
                    0,
                )
                try {
                    if (Os.write(fd, bytes, 0, bytes.size) != bytes.size) return false
                } finally {
                    Os.close(fd)
                }
            }
            return px == 0 || (maxX > 0 && panel != null)
        } catch (_: IOException) {
            return false
        } catch (_: ErrnoException) {
            return false
        }
    }
}
