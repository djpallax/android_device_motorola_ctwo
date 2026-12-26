/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.ctwo.edgetouch

import android.app.ActivityManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.UserHandle
import androidx.preference.PreferenceManager

/** The system-user service is the sole writer of the global touchscreen setting. */
class EdgeTouchService : Service(), SensorEventListener {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private var sensors: SensorManager? = null
    private var active = false
    private var table = false
    private val flat = mutableMapOf<Sensor, Boolean>()
    private var retries = 0

    private val goHeld = Runnable {
        table = false
        updateNode()
    }
    private val retry = Runnable { updateNode() }
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        updateNode(resetRetries = true)
    }
    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshState()
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = PreferenceManager.getDefaultSharedPreferences(this)
        sensors = getSystemService(SensorManager::class.java)
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        registerReceiver(
            stateReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_SWITCHED)
            },
            Context.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        refreshState()
        return START_STICKY
    }

    private fun refreshState() {
        val enabled = ActivityManager.getCurrentUser() == UserHandle.USER_SYSTEM &&
            getSystemService(PowerManager::class.java)?.isInteractive == true
        if (active != enabled) {
            active = enabled
            stopTracking()
            if (active) startTracking()
        }
        updateNode(resetRetries = true)
    }

    private fun startTracking() {
        val manager = sensors ?: return
        val available = manager.getSensorList(Sensor.TYPE_ALL)
        for (type in FLAT_TYPES) {
            val sensor = available.firstOrNull { it.stringType == type && it.isWakeUpSensor }
            if (sensor == null ||
                !manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler)
            ) {
                // A partial sensor set cannot reliably distinguish both faces.
                // Leave rejection at the user's hand setting, off by default.
                stopTracking()
                return
            }
            flat[sensor] = false
        }
    }

    private fun stopTracking() {
        sensors?.unregisterListener(this)
        handler.removeCallbacks(goHeld)
        flat.clear()
        table = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!active || event.sensor !in flat) return
        val value = event.values.firstOrNull()?.takeIf { it.isFinite() } ?: return
        val on = value > 0f
        if (flat[event.sensor] == on) return
        flat[event.sensor] = on
        handler.removeCallbacks(goHeld)
        if (flat.containsValue(true)) {
            table = true
            updateNode(resetRetries = true)
        } else if (table) {
            val delay = prefs.getInt(EdgeController.KEY_HELD_DELAY, 2000).coerceIn(0, 5000)
            handler.postDelayed(goHeld, delay.toLong())
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    private fun updateNode(resetRetries: Boolean = false) {
        handler.removeCallbacks(retry)
        if (resetRetries) retries = 0
        val widthPx = when {
            !active -> 0
            table -> if (prefs.getBoolean(EdgeController.KEY_TABLE_ENABLED, true)) {
                prefs.getInt(EdgeController.KEY_TABLE_PX, 40)
            } else 0
            prefs.getBoolean(EdgeController.KEY_HELD_ENABLED, false) ->
                prefs.getInt(EdgeController.KEY_HELD_PX, 8)
            else -> 0
        }
        val applied = EdgeController.apply(this, widthPx)
        // Re-read the kernel state after resume, first touch or driver reprobe.
        // Bound retries for failures while inactive so the service can idle.
        if (widthPx > 0 || (!applied && retries++ < MAX_IDLE_RETRIES)) {
            handler.postDelayed(retry, RETRY_MS)
        }
    }

    override fun onDestroy() {
        active = false
        stopTracking()
        handler.removeCallbacksAndMessages(null)
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        unregisterReceiver(stateReceiver)
        EdgeController.apply(this, 0)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private val FLAT_TYPES = listOf("com.motorola.sensor.flat_up", "com.motorola.sensor.flat_down")
        private const val RETRY_MS = 2000L
        private const val MAX_IDLE_RETRIES = 5
    }
}
