package com.callrecorder.screen.recorder

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.callrecorder.screen.i18n.tr

/**
 * Floating confirmation modal shown right after an uncommitted Replay Buffer call ends,
 * so the user can still choose to save or discard the buffered video even if the other party
 * hung up unexpectedly or they forgot to tap "保存" during the call.
 */
class ReplayConfirmOverlay(
    private val context: Context,
    private val onSaveClicked: () -> Unit,
    private val onDiscardClicked: () -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: View? = null

    fun show(durationSec: Long, segmentCount: Int): Boolean {
        hide()
        if (!Settings.canDrawOverlays(context)) return false

        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.argb(245, 30, 33, 40))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.argb(140, 100, 181, 246))
            }
        }

        val title = TextView(context).apply {
            text = context.tr("通话已结束，是否保存回溯录屏？", "Call Ended — Save Replay Recording?", "通話已結束，是否儲存回溯錄影？")
            setTextColor(Color.WHITE)
            textSize = 15f
            paint.isFakeBoldText = true
        }

        val timeStr = String.format("%02d:%02d", durationSec / 60, durationSec % 60)
        val desc = TextView(context).apply {
            text = context.tr(
                "本次通话未点击锁定保存，但已为你保留最近回溯缓存（约 $timeStr，共 $segmentCount 段）。\n点击「保存」将合并写入录像库，点击「丢弃」则立即清理不占空间。",
                "You didn't lock save during the call, but the recent replay buffer (~$timeStr, $segmentCount segments) is still available.\nTap Save to merge into your Library, or Discard to delete it immediately.",
                "本次通話未點擊鎖定儲存，但已為您保留最近回溯快取（約 $timeStr，共 $segmentCount 段）。\n點擊「儲存」將合併寫入錄影庫，點擊「捨棄」則立即清理不佔空間。"
            )
            setTextColor(Color.argb(215, 230, 235, 245))
            textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(14)
            }
        }

        val btnDiscard = TextView(context).apply {
            text = context.tr("确认丢弃", "Discard", "確認捨棄")
            setTextColor(Color.argb(230, 220, 220, 225))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.argb(90, 120, 125, 135))
                cornerRadius = dp(16).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(10)
            }
            setOnClickListener {
                hide()
                onDiscardClicked()
            }
        }

        val btnSave = TextView(context).apply {
            text = context.tr("保存至录像库", "Save to Library", "儲存至錄影庫")
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            paint.isFakeBoldText = true
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2E7D32"))
                cornerRadius = dp(16).toFloat()
            }
            setOnClickListener {
                hide()
                onSaveClicked()
            }
        }

        btnRow.addView(btnDiscard)
        btnRow.addView(btnSave)
        card.addView(title)
        card.addView(desc)
        card.addView(btnRow)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val widthPx = (context.resources.displayMetrics.widthPixels * 0.88f).toInt()
        val params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        return try {
            wm.addView(card, params)
            rootView = card
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun hide() {
        val v = rootView ?: return
        rootView = null
        try {
            wm.removeView(v)
        } catch (_: Throwable) {
        }
    }
}
