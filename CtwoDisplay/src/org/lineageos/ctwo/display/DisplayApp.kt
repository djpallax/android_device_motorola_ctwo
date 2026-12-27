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

/** Persistent: keeps applying the per mode gains from boot on. */
class DisplayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        RefreshCap.restore(this)
        Calibration.init(this)
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                Calibration.reapplySoon()
            }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_LOCKED_BOOT_COMPLETED)
        })
    }
}
