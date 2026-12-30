/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.ctwo.display

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Paint
import android.view.View

/**
 * Test pattern for comparing refresh rates: OLED panels shift most in the dark grays,
 * so it has a fine near-black step row, a full gray ramp, sRGB vs Display P3 primaries
 * (needs the wide color window mode) and a few reference patches.
 */
class PatternView(context: Context) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(160, 160, 160)
        textSize = 28f
    }
    private val names = resources.getStringArray(R.array.hz_patterns)
    private val p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
    private val srgb = ColorSpace.get(ColorSpace.Named.SRGB)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
            MeasureSpec.getSize(heightMeasureSpec))
    }

    private fun label(c: Canvas, s: String, y: Float) {
        c.drawText(s, 12f, y - 8f, text)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val rowH = (height - 2 * TOP) / 8f
        c.drawColor(Color.BLACK)
        // Below the camera cutout
        var y = TOP

        // 1: near black, 0..30 in steps of 2 (where the 60/90 Hz lift shows first)
        val dark = 16
        for (i in 0 until dark) {
            val v = i * 2
            p.color = Color.rgb(v, v, v)
            c.drawRect(w * i / dark, y + 34f, w * (i + 1) / dark, y + rowH, p)
        }
        label(c, names[0], y + 32f)
        y += rowH

        // 2: dark grays 32..96
        for (i in 0 until dark) {
            val v = 32 + i * 4
            p.color = Color.rgb(v, v, v)
            c.drawRect(w * i / dark, y + 34f, w * (i + 1) / dark, y + rowH, p)
        }
        label(c, names[1], y + 32f)
        y += rowH

        // 3: full ramp 0..255
        val steps = 64
        for (i in 0 until steps) {
            val v = (i * 255f / (steps - 1)).toInt()
            p.color = Color.rgb(v, v, v)
            c.drawRect(w * i / steps, y + 34f, w * (i + 1) / steps + 1, y + rowH, p)
        }
        label(c, names[2], y + 32f)
        y += rowH

        // 4-5: primaries, sRGB on top, Display P3 below
        val prim = arrayOf(
            floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f),
            floatArrayOf(0f, 1f, 1f), floatArrayOf(1f, 0f, 1f), floatArrayOf(1f, 1f, 0f),
        )
        for ((row, space) in listOf(srgb, p3).withIndex()) {
            for ((i, rgb) in prim.withIndex()) {
                p.setColor(Color.pack(rgb[0], rgb[1], rgb[2], 1f, space))
                c.drawRect(w * i / prim.size, y + 34f, w * (i + 1) / prim.size, y + rowH, p)
            }
            label(c, names[3 + row], y + 32f)
            y += rowH
        }

        // 6: per channel dark ramps (tint shifts show here)
        for ((i, ch) in arrayOf(0, 1, 2).withIndex()) {
            val segW = w / 3f
            for (s in 0 until 8) {
                val v = 8 + s * 8
                p.color = when (ch) {
                    0 -> Color.rgb(v, 0, 0)
                    1 -> Color.rgb(0, v, 0)
                    else -> Color.rgb(0, 0, v)
                }
                c.drawRect(segW * i + segW * s / 8, y + 34f, segW * i + segW * (s + 1) / 8, y + rowH, p)
            }
        }
        label(c, names[5], y + 32f)
        y += rowH

        // 7: references: white, 50 % gray, 18 % gray, skin tones
        val refs = intArrayOf(
            Color.WHITE, Color.rgb(188, 188, 188), Color.rgb(118, 118, 118),
            Color.rgb(46, 46, 46), Color.rgb(224, 172, 140), Color.rgb(141, 85, 54),
        )
        for ((i, col) in refs.withIndex()) {
            p.color = col
            c.drawRect(w * i / refs.size, y + 34f, w * (i + 1) / refs.size, y + rowH, p)
        }
        label(c, names[6], y + 32f)
        y += rowH

        // 8: 1 px black/white checker next to flat 50 % (gamma check)
        val half = w / 2f
        p.color = Color.WHITE
        val cy0 = y + 34f
        var yy = cy0
        while (yy < y + rowH) {
            c.drawRect(0f, yy, half, yy + 1f, p)
            yy += 2f
        }
        p.color = Color.rgb(186, 186, 186)
        c.drawRect(half, cy0, w, y + rowH, p)
        label(c, names[7], y + 32f)
    }

    companion object {
        private const val TOP = 130f
    }
}
