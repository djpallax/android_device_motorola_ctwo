/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.ctwo.display

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Loads the measured gamma difference between refresh rates into the display driver,
 * which adds it to the gamma LUT in the same commit that changes the rate. The table
 * is in /system_ext/etc, in the syntax of the driver node (see sde_hz_gamma.c).
 *
 * To calibrate a panel without a new build, a table can be set from adb, with its lines
 * joined by ";": settings put global ctwo_hz_gamma_table "...". Delete it to go back.
 */
object HzGamma {
    private const val TAG = "CtwoDisplay"
    private const val NODE = "/sys/class/drm/sde-crtc-0/hz_gamma"
    private const val TABLE = "/system_ext/etc/ctwo_hz_gamma.txt"
    private const val PREFS = "hz_gamma"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_STRENGTH = "strength"
    private const val OVERRIDE = "ctwo_hz_gamma_table"
    private const val KEY_TUNE = "tune_"
    const val MAX_STRENGTH = 150

    /** +-10 % in half percents. */
    const val MAX_TUNE = 20

    /** Panel codes (0..1023) between which the dark tones adjustment fades out. */
    private const val DARK_FULL = 128f
    private const val DARK_END = 514f
    private const val GAMMA = 2.2f

    /** A sysfs write is limited to one page. */
    private const val CHUNK = 3500
    private const val MAX_DELTA = 96 * 16

    private fun prefs(ctx: Context) = ctx.createDeviceProtectedStorageContext()
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun supported() = File(NODE).canWrite()

    /** Off by default: not every panel shows the difference. */
    fun enabled(ctx: Context) = prefs(ctx).getBoolean(KEY_ENABLED, false)

    /** It used to be on by default: keep it on for whoever had adjusted it. */
    fun migrate(ctx: Context) {
        val p = prefs(ctx)
        if (!p.contains(KEY_ENABLED) && p.all.keys.any { it.startsWith(KEY_TUNE) }) {
            p.edit().putBoolean(KEY_ENABLED, true).apply()
        }
    }

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, on).apply()
        apply(ctx)
    }

    /** Percentage of the measured correction. */
    fun strength(ctx: Context) = prefs(ctx).getInt(KEY_STRENGTH, 100)

    fun setStrength(ctx: Context, percent: Int) {
        prefs(ctx).edit().putInt(KEY_STRENGTH, percent.coerceIn(0, MAX_STRENGTH)).apply()
        apply(ctx)
    }

    /** User adjustments of one rate: all tones, dark tones and each color channel. */
    enum class Tune(val key: String, val channel: Int = -1) {
        ALL("all"), DARK("dark"), RED("r", 0), GREEN("g", 1), BLUE("b", 2)
    }

    /** In half percents of light, over the measured table. */
    fun tune(ctx: Context, rate: Int, tune: Tune) =
        prefs(ctx).getInt(tuneKey(rate, tune), 0).coerceIn(-MAX_TUNE, MAX_TUNE)

    fun setTune(ctx: Context, rate: Int, tune: Tune, value: Int) {
        prefs(ctx).edit()
            .putInt(tuneKey(rate, tune), value.coerceIn(-MAX_TUNE, MAX_TUNE)).apply()
    }

    fun resetTune(ctx: Context) {
        val p = prefs(ctx)
        val e = p.edit()
        p.all.keys.filter { it.startsWith(KEY_TUNE) }.forEach { e.remove(it) }
        e.apply()
        apply(ctx)
    }

    private fun tuneKey(rate: Int, tune: Tune) = "$KEY_TUNE${rate}_${tune.key}"

    /** Driver state, one "name values" pair per line. Empty without driver support. */
    fun state(): Map<String, String> = runCatching {
        File(NODE).readLines().filter { it.contains(' ') }
            .associate { it.substringBefore(' ') to it.substringAfter(' ') }
    }.getOrDefault(emptyMap())

    /** Loads the table if the driver lost it (or never had it). */
    fun ensure(ctx: Context) {
        if (state()["enable"] != if (enabled(ctx)) "1" else "0") apply(ctx)
    }

    @Synchronized
    fun apply(ctx: Context): Boolean {
        if (!supported()) return false
        return runCatching {
            if (enabled(ctx)) {
                val percent = strength(ctx)
                val lines = table(ctx)
                    .map { it.substringBefore('#').trim() }
                    .filter { it.isNotEmpty() }
                    .let { adjust(ctx, it, percent) }
                val chunk = StringBuilder()
                for (line in lines + "enable 1") {
                    if (chunk.length + line.length + 1 > CHUNK) {
                        write(chunk.toString())
                        chunk.clear()
                    }
                    chunk.append(line).append('\n')
                }
                write(chunk.toString())
            } else {
                write("enable 0\n")
            }
            val tunes = prefs(ctx).all.filter { it.key.startsWith(KEY_TUNE) && it.value != 0 }
            Log.i(TAG, "hz gamma enabled=${enabled(ctx)} strength=${strength(ctx)} $tunes")
        }.onFailure { Log.e(TAG, "hz gamma table rejected", it) }.isSuccess
    }

    private fun table(ctx: Context): List<String> {
        val test = Settings.Global.getString(ctx.contentResolver, OVERRIDE)
        return if (test.isNullOrBlank()) File(TABLE).readLines() else test.split(';')
    }

    /** Applies a test table as soon as it is set or deleted. */
    fun watch(ctx: Context) {
        ctx.contentResolver.registerContentObserver(Settings.Global.getUriFor(OVERRIDE), false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    apply(ctx)
                }
            })
    }

    /**
     * Scales the measured corrections and adds the user adjustment of each rate.
     * Lines are "d rate backlight channel values", values in 1/16 of a panel code.
     */
    private fun adjust(ctx: Context, lines: List<String>, percent: Int): List<String> {
        fun ints(name: String) = lines.first { it.startsWith("$name ") }
            .split(' ').drop(1).map { it.toInt() }
        val tones = ints("tone")
        val gains = ints("rates").map { rate ->
            val light = Tune.entries.associateWith { tune(ctx, rate, it) / 200f }
            listOf(Tune.RED, Tune.GREEN, Tune.BLUE).map { color ->
                tones.map { t ->
                    val weight = ((DARK_END - t) / (DARK_END - DARK_FULL)).coerceIn(0f, 1f)
                    (1 + light.getValue(Tune.ALL) + light.getValue(Tune.DARK) * weight +
                        light.getValue(color)).pow(1 / GAMMA) - 1
                }
            }
        }
        // Without "reset" a loaded table is replaced in place, with no uncorrected frame.
        val loaded = state()["enable"] == "1"
        return lines.filterNot { loaded && it == "reset" }.map { line ->
            if (!line.startsWith("d ")) return@map line
            val f = line.split(' ')
            val gain = gains[f[1].toInt()][f[3].toInt()]
            (f.take(4) + f.drop(4).mapIndexed { i, v ->
                val d = v.toInt() * percent / 100f
                (d + (tones[i] * 16 + d) * gain[i]).roundToInt()
                    .coerceIn(-MAX_DELTA, MAX_DELTA)
            }).joinToString(" ")
        }
    }

    private fun write(s: String) = FileOutputStream(NODE).use { it.write(s.toByteArray()) }
}
