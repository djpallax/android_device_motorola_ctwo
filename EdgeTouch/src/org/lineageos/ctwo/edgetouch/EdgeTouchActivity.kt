/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.ctwo.edgetouch

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.view.MenuItem
import androidx.preference.Preference
import androidx.preference.SeekBarPreference
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import com.android.settingslib.collapsingtoolbar.R as CR
import com.android.settingslib.widget.SettingsBasePreferenceFragment

class EdgeTouchActivity : CollapsingToolbarBaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (UserHandle.myUserId() != UserHandle.USER_SYSTEM) {
            finish()
            return
        }
        startService(Intent(this, EdgeTouchService::class.java))
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(CR.id.content_frame, EdgeTouchFragment())
                .commit()
        }
    }
}

/**
 * Settings screen. The preview illustrates the configured strips. The service owns all writes.
 */
class EdgeTouchFragment : SettingsBasePreferenceFragment() {
    private val handler = Handler(Looper.getMainLooper())
    private val left = ColorDrawable(STRIP_COLOR)
    private val right = ColorDrawable(STRIP_COLOR)
    private var shown = false

    private val hide = Runnable { hideStrips() }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.edge_touch, rootKey)
        for (key in arrayOf(EdgeController.KEY_TABLE_PX, EdgeController.KEY_HELD_PX)) {
            findPreference<SeekBarPreference>(key)?.apply {
                updatesContinuously = true
                onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, value ->
                        showStrips(value as Int)
                        true
                    }
            }
        }
    }

    private fun showStrips(px: Int) {
        val decor = activity?.window?.decorView ?: return
        val w = decor.width
        if (w <= 0 || decor.height < w) return
        val physicalWidth = EdgeController.panelWidth(requireContext()) ?: return
        val width = (px.coerceIn(0, EdgeController.MAX_WIDTH_PX).toLong() * w /
            physicalWidth).toInt().coerceAtMost(w / 2)
        val h = decor.height
        left.setBounds(0, 0, width, h)
        right.setBounds(w - width, 0, w, h)
        if (!shown) {
            decor.overlay.add(left)
            decor.overlay.add(right)
            shown = true
        }
        decor.invalidate()
        handler.removeCallbacks(hide)
        handler.postDelayed(hide, PREVIEW_MS)
    }

    private fun hideStrips() {
        handler.removeCallbacks(hide)
        if (shown) {
            activity?.window?.decorView?.overlay?.apply {
                remove(left)
                remove(right)
            }
            shown = false
        }
    }

    override fun onPause() {
        hideStrips()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return if (item.itemId == android.R.id.home) {
            activity?.onBackPressedDispatcher?.onBackPressed()
            true
        } else {
            false
        }
    }

    companion object {
        private val STRIP_COLOR = Color.argb(110, 255, 0, 0)
        private const val PREVIEW_MS = 4000L
    }
}
