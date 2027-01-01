package com.callrecorder.screen.recorder

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.callrecorder.screen.i18n.tr
import kotlin.math.abs

/**
 * Compact draggable floating pill displayed during recording.
 * - Normal / Committed Replay: [dot] [00:00] [暂停/继续] [停止]
 * - Uncommitted Replay Buffer: [dot] [回溯 00:00] [保存] [放弃]
 */
class FloatingControlOverlay(
    private val context: Context,
    private val onCommitReplayClicked: () -> Unit,
    private val onPauseResumeClicked: () -> Unit,
    private val onStopClicked: () -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: View? = null
    private var timerText: TextView? = null
    private var dotView: View? = null
    private var btnSaveReplay: TextView? = null
    private var btnPauseResume: TextView? = null
    private var btnStop: TextView? = null
    private var containerBg: GradientDrawable? = null

    @SuppressLint("ClickableViewAccessibility")
    fun show(isReplayUncommitted: Boolean) {
        if (rootView != null) {
            setUiState(isReplayUncommitted, false)
            return
        }
        if (!Settings.canDrawOverlays(context)) return

        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val bg = GradientDrawable().apply {
            setColor(Color.argb(220, 26, 28, 34))
            cornerRadius = dp(24).toFloat()
            setStroke(dp(1), Color.argb(140, 255, 82, 82))
        }
        containerBg = bg

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = bg
        }

        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FF5252"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                marginEnd = dp(8)
            }
        }

        val tvTime = TextView(context).apply {
            text = "00:00"
            setTextColor(Color.WHITE)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
        }

        val saveBtn = TextView(context).apply {
            text = context.tr("保存", "Save", "儲存")
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2E7D32"))
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { onCommitReplayClicked() }
        }

        val pauseBtn = TextView(context).apply {
            text = context.tr("暂停", "Pause", "暫停")
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#455A64"))
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { onPauseResumeClicked() }
        }

        val stopBtn = TextView(context).apply {
            text = context.tr("停止", "Stop", "停止")
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E53935"))
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener { onStopClicked() }
        }

        container.addView(dot)
        container.addView(tvTime)
        container.addView(saveBtn)
        container.addView(pauseBtn)
        container.addView(stopBtn)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(16)
            y = dp(120)
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var dragging = false

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (touchX - event.rawX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) dragging = true
                    if (dragging) {
                        params.x = initialX + dx
                        params.y = initialY + dy
                        try {
                            wm.updateViewLayout(container, params)
                        } catch (_: Throwable) {
                        }
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(container, params)
            rootView = container
            timerText = tvTime
            dotView = dot
            btnSaveReplay = saveBtn
            btnPauseResume = pauseBtn
            btnStop = stopBtn
            setUiState(isReplayUncommitted, false)
        } catch (_: Throwable) {
        }
    }

    fun setUiState(isReplayUncommitted: Boolean, isPaused: Boolean) {
        val density = context.resources.displayMetrics.density
        val strokePx = (1 * density).toInt()
        if (isReplayUncommitted) {
            btnSaveReplay?.visibility = View.VISIBLE
            btnSaveReplay?.text = context.tr("保存", "Save", "儲存")
            btnPauseResume?.visibility = View.GONE
            btnStop?.text = context.tr("放弃", "Drop", "放棄")
            containerBg?.setStroke(strokePx, Color.argb(170, 66, 165, 245))
        } else {
            btnSaveReplay?.visibility = View.GONE
            btnPauseResume?.visibility = View.VISIBLE
            btnPauseResume?.text = if (isPaused) {
                context.tr("继续", "Resume", "繼續")
            } else {
                context.tr("暂停", "Pause", "暫停")
            }
            (btnPauseResume?.background as? GradientDrawable)?.setColor(
                if (isPaused) Color.parseColor("#1976D2") else Color.parseColor("#455A64")
            )
            btnStop?.text = context.tr("停止", "Stop", "停止")
            containerBg?.setStroke(
                strokePx,
                if (isPaused) Color.argb(170, 255, 193, 7) else Color.argb(170, 255, 82, 82)
            )
        }
    }

    fun updateTimer(label: String, audioPeak: Int, isReplayUncommitted: Boolean, isPaused: Boolean) {
        timerText?.text = label
        setUiState(isReplayUncommitted, isPaused)
        val dot = dotView ?: return
        val bg = dot.background as? GradientDrawable ?: return
        val color = when {
            isPaused -> Color.parseColor("#FFC107")
            audioPeak > 2000 -> Color.parseColor("#00E676")
            audioPeak > 200 -> Color.parseColor("#FFD740")
            isReplayUncommitted -> Color.parseColor("#42A5F5")
            else -> Color.parseColor("#FF5252")
        }
        bg.setColor(color)
    }

    fun hide() {
        val v = rootView ?: return
        rootView = null
        timerText = null
        dotView = null
        btnSaveReplay = null
        btnPauseResume = null
        btnStop = null
        containerBg = null
        try {
            wm.removeView(v)
        } catch (_: Throwable) {
        }
    }
}
