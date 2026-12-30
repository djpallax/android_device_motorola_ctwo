/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.ctwo.display

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.os.UserHandle
import android.view.Display

/** Persistent: loads the calibration of each refresh rate from boot on. */
class DisplayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        RefreshCap.restore(this)
        HzGamma.migrate(this)
        HzGamma.apply(this)
        HzGamma.watch(this)
        if (UserHandle.myUserId() == UserHandle.USER_SYSTEM) {
            registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    syncBatterySaver()
                }
            }, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
            syncBatterySaver()
        }
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                HzGamma.ensure(this@DisplayApp)
            }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_LOCKED_BOOT_COMPLETED)
        })
    }

    // Android's saver caps rendering only. Restrict the internal panel separately.
    // Zero releases this process's vote without changing the user's refresh settings.
    private fun syncBatterySaver() {
        val saver = getSystemService(PowerManager::class.java)!!.isPowerSaveMode
        getSystemService(DisplayManager::class.java)!!.requestMaxRefreshRate(
            Display.DEFAULT_DISPLAY, if (saver) 60f else 0f
        )
    }
}
