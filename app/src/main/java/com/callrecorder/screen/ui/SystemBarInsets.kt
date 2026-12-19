package com.callrecorder.screen.ui

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/**
 * Applies Android 15+ Edge-to-Edge safe insets (status bar + display cutout on [topView],
 * navigation bar + IME on [bottomView]) while preserving each view's original XML/code padding.
 */
object SystemBarInsets {

    fun apply(topView: View?, bottomView: View? = null, includeImeOnBottom: Boolean = false) {
        if (topView != null) {
            val baseTop = topView.paddingTop
            val baseLeft = topView.paddingLeft
            val baseRight = topView.paddingRight
            ViewCompat.setOnApplyWindowInsetsListener(topView) { v, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
                )
                v.updatePadding(
                    top = baseTop + bars.top,
                    left = baseLeft + bars.left,
                    right = baseRight + bars.right
                )
                insets
            }
            ViewCompat.requestApplyInsets(topView)
        }
        if (bottomView != null) {
            val baseBottom = bottomView.paddingBottom
            ViewCompat.setOnApplyWindowInsetsListener(bottomView) { v, insets ->
                val mask = if (includeImeOnBottom) {
                    WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
                } else {
                    WindowInsetsCompat.Type.navigationBars()
                }
                val bars = insets.getInsets(mask)
                v.updatePadding(bottom = baseBottom + bars.bottom)
                insets
            }
            ViewCompat.requestApplyInsets(bottomView)
        }
    }
}
