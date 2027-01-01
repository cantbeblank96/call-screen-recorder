package com.callrecorder.screen.shizuku

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.callrecorder.screen.IOverlayActionCallback
import com.callrecorder.screen.i18n.LanguageManager
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Floating control pill hosted inside the UID 2000 (com.android.shell) Shizuku UserService.
 *
 * Because com.android.shell holds INTERNAL_SYSTEM_WINDOW and ACCESS_SURFACE_FLINGER,
 * this window can legally set:
 *   1. WindowManager.LayoutParams.PRIVATE_FLAG_IS_ROUNDED_CORNERS_OVERLAY (WMS auto-sets skip-screenshot)
 *   2. SurfaceControl.Transaction.setSkipScreenshot(sc, true) / SKIP_SCREENSHOT flag
 *
 * Result: 100% visible & interactive on the physical display, yet 100% omitted (zero black box!)
 * from MediaProjection screen recordings and screenshots.
 */
class PrivilegedFloatingOverlay {

    private var uiThread: HandlerThread? = null
    private var uiHandler: Handler? = null
    private var wm: WindowManager? = null
    private var rootView: View? = null
    private var timerText: TextView? = null
    private var dotView: View? = null
    private var btnSaveReplay: TextView? = null
    private var btnPauseResume: TextView? = null
    private var btnStop: TextView? = null
    private var containerBg: GradientDrawable? = null
    private var density: Float = 3f
    private var actionCallback: IOverlayActionCallback? = null
    @Volatile
    var lastError: String = ""
        private set
    @Volatile
    private var langMode: String = detectSystemLang()

    private fun detectSystemLang(): String {
        val sys = Locale.getDefault()
        return when {
            sys.language.equals("en", ignoreCase = true) -> LanguageManager.LANG_EN
            sys.language.equals("zh", ignoreCase = true) &&
                (sys.country.equals("TW", ignoreCase = true) ||
                    sys.country.equals("HK", ignoreCase = true) ||
                    sys.script.equals("Hant", ignoreCase = true)) -> LanguageManager.LANG_ZH_TW
            else -> LanguageManager.LANG_ZH_CN
        }
    }

    private fun tr(zhCn: String, en: String, zhTw: String = zhCn): String = when (langMode) {
        LanguageManager.LANG_EN -> en
        LanguageManager.LANG_ZH_TW -> zhTw
        else -> zhCn
    }

    private fun ensureUiHandler(): Handler {
        synchronized(this) {
            val existing = uiHandler
            val thread = uiThread
            if (existing != null && thread != null && thread.isAlive) {
                return existing
            }
            val newThread = HandlerThread("PrivilegedOverlayUI").apply { start() }
            val newHandler = Handler(newThread.looper)
            uiThread = newThread
            uiHandler = newHandler
            return newHandler
        }
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi")
    private fun createWindowUiContext(shellCtx: Context): Context {
        val dm = shellCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        val base = when {
            display != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                try {
                    shellCtx.createDisplayContext(display)
                        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                } catch (_: Throwable) {
                    shellCtx.createDisplayContext(display)
                }
            }
            display != null -> shellCtx.createDisplayContext(display)
            else -> shellCtx
        }
        // Preserve com.android.shell opPackageName & AttributionSource for WMS / AppOps
        val uid = Process.myUid()
        val targetPkg = if (uid == 2000) "com.android.shell" else "android"
        try {
            val ctxImplClass = Class.forName("android.app.ContextImpl")
            if (ctxImplClass.isInstance(base)) {
                ctxImplClass.getDeclaredField("mOpPackageName").apply { isAccessible = true }.set(base, targetPkg)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val attrSource = AttributionSource.Builder(uid).setPackageName(targetPkg).build()
                    ctxImplClass.getDeclaredField("mAttributionSource").apply { isAccessible = true }.set(base, attrSource)
                }
            }
        } catch (_: Throwable) {
        }
        return ContextThemeWrapper(base, android.R.style.Theme_DeviceDefault)
    }

    fun show(isReplayUncommitted: Boolean, callback: IOverlayActionCallback?): Boolean {
        lastError = ""
        langMode = detectSystemLang()
        val shellCtx = ShellContextHelper.createShellContext()
        if (shellCtx == null) {
            lastError = "createShellContext returned null"
            return false
        }
        val handler = ensureUiHandler()
        actionCallback = callback

        val ok = AtomicBoolean(false)
        val latch = CountDownLatch(1)

        handler.post {
            try {
                hideOnMainThread()
                val uiCtx = createWindowUiContext(shellCtx)
                val windowManager = uiCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                    ?: shellCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                if (windowManager == null) {
                    lastError = "WindowManager is null"
                    latch.countDown()
                    return@post
                }
                wm = windowManager
                density = uiCtx.resources.displayMetrics.density
                fun dp(v: Int) = (v * density).toInt()

                val bg = GradientDrawable().apply {
                    setColor(Color.argb(220, 26, 28, 34))
                    cornerRadius = dp(24).toFloat()
                    setStroke(dp(1), Color.argb(170, 16, 185, 129))
                }
                containerBg = bg

                val container = LinearLayout(uiCtx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    background = bg
                }

                val dot = View(uiCtx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#FF5252"))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                        marginEnd = dp(8)
                    }
                }

                val tvTime = TextView(uiCtx).apply {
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

                val saveBtn = TextView(uiCtx).apply {
                    text = tr("保存", "Save", "儲存")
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
                    setOnClickListener {
                        try {
                            actionCallback?.onCommitReplay()
                        } catch (_: Throwable) {
                        }
                    }
                }

                val pauseBtn = TextView(uiCtx).apply {
                    text = tr("暂停", "Pause", "暫停")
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
                    setOnClickListener {
                        try {
                            actionCallback?.onPauseResume()
                        } catch (_: Throwable) {
                        }
                    }
                }

                val stopBtn = TextView(uiCtx).apply {
                    text = tr("停止", "Stop", "停止")
                    setTextColor(Color.WHITE)
                    textSize = 12f
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#E53935"))
                        cornerRadius = dp(14).toFloat()
                    }
                    setOnClickListener {
                        try {
                            actionCallback?.onStopRecording()
                        } catch (_: Throwable) {
                        }
                    }
                }

                container.addView(dot)
                container.addView(tvTime)
                container.addView(saveBtn)
                container.addView(pauseBtn)
                container.addView(stopBtn)

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.END
                    x = dp(16)
                    y = dp(120)
                    title = "ScreenRecorderOverlay"
                }

                applySkipScreenshotLayoutFlags(params)

                var initialX = 0
                var initialY = 0
                var touchX = 0f
                var touchY = 0f
                var dragging = false

                @SuppressLint("ClickableViewAccessibility")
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
                                    windowManager.updateViewLayout(container, params)
                                    applySkipScreenshotToSurface(container)
                                } catch (_: Throwable) {
                                }
                            }
                            true
                        }
                        else -> false
                    }
                }

                try {
                    windowManager.addView(container, params)
                } catch (firstErr: Throwable) {
                    // Retry without privateFlags if ROM restricts them (SurfaceControl.setSkipScreenshot still applies)
                    try {
                        WindowManager.LayoutParams::class.java.getField("privateFlags").setInt(params, 0)
                        windowManager.addView(container, params)
                    } catch (secondErr: Throwable) {
                        lastError = "${firstErr.javaClass.simpleName}: ${firstErr.message} / retry: ${secondErr.message}"
                        throw secondErr
                    }
                }
                rootView = container
                timerText = tvTime
                dotView = dot
                btnSaveReplay = saveBtn
                btnPauseResume = pauseBtn
                btnStop = stopBtn
                setUiStateOnMainThread(isReplayUncommitted, false)

                // Reinforce skip-screenshot at SurfaceControl level once ViewRootImpl creates its SurfaceControl
                container.post { applySkipScreenshotToSurface(container) }
                container.postDelayed({ applySkipScreenshotToSurface(container) }, 250L)

                ok.set(true)
            } catch (t: Throwable) {
                if (lastError.isEmpty()) lastError = "${t.javaClass.simpleName}: ${t.message}"
                ok.set(false)
            } finally {
                latch.countDown()
            }
        }

        try {
            if (!latch.await(2500L, TimeUnit.MILLISECONDS)) {
                lastError = "overlay UI thread timed out"
            }
        } catch (_: Throwable) {
        }
        return ok.get()
    }

    fun update(label: String, audioPeak: Int, isReplayUncommitted: Boolean, isPaused: Boolean) {
        when {
            label.startsWith("Paused ") || label.startsWith("Replay ") -> langMode = LanguageManager.LANG_EN
            label.startsWith("暫停 ") -> langMode = LanguageManager.LANG_ZH_TW
            label.startsWith("暂停 ") -> langMode = LanguageManager.LANG_ZH_CN
        }
        val handler = uiHandler ?: return
        handler.post {
            val tv = timerText ?: return@post
            tv.text = label
            setUiStateOnMainThread(isReplayUncommitted, isPaused)
            val dot = dotView ?: return@post
            val bg = dot.background as? GradientDrawable ?: return@post
            val color = when {
                isPaused -> Color.parseColor("#FFC107")
                audioPeak > 2000 -> Color.parseColor("#00E676")
                audioPeak > 200 -> Color.parseColor("#FFD740")
                isReplayUncommitted -> Color.parseColor("#42A5F5")
                else -> Color.parseColor("#FF5252")
            }
            bg.setColor(color)
            rootView?.let { applySkipScreenshotToSurface(it) }
        }
    }

    fun hide() {
        val handler = uiHandler
        actionCallback = null
        if (handler != null) {
            handler.post { hideOnMainThread() }
        } else {
            hideOnMainThread()
        }
    }

    private fun hideOnMainThread() {
        val v = rootView ?: return
        rootView = null
        timerText = null
        dotView = null
        btnSaveReplay = null
        btnPauseResume = null
        btnStop = null
        containerBg = null
        try {
            wm?.removeView(v)
        } catch (_: Throwable) {
        }
    }

    private fun setUiStateOnMainThread(isReplayUncommitted: Boolean, isPaused: Boolean) {
        val strokePx = (1 * density).toInt().coerceAtLeast(1)
        if (isReplayUncommitted) {
            btnSaveReplay?.visibility = View.VISIBLE
            btnSaveReplay?.text = tr("保存", "Save", "儲存")
            btnPauseResume?.visibility = View.GONE
            btnStop?.text = tr("放弃", "Drop", "放棄")
            containerBg?.setStroke(strokePx, Color.argb(170, 66, 165, 245))
        } else {
            btnSaveReplay?.visibility = View.GONE
            btnPauseResume?.visibility = View.VISIBLE
            btnPauseResume?.text = if (isPaused) tr("继续", "Resume", "繼續") else tr("暂停", "Pause", "暫停")
            (btnPauseResume?.background as? GradientDrawable)?.setColor(
                if (isPaused) Color.parseColor("#1976D2") else Color.parseColor("#455A64")
            )
            btnStop?.text = tr("停止", "Stop", "停止")
            containerBg?.setStroke(
                strokePx,
                if (isPaused) Color.argb(170, 255, 193, 7) else Color.argb(170, 16, 185, 129)
            )
        }
    }

    /**
     * Dynamically sets PRIVATE_FLAG_IS_ROUNDED_CORNERS_OVERLAY (which instructs WMS/SurfaceFlinger
     * to mark the layer with eLayerSkipScreenshot) + PRIVATE_FLAG_TRUSTED_OVERLAY if available.
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi")
    private fun applySkipScreenshotLayoutFlags(params: WindowManager.LayoutParams) {
        try {
            val lpClass = WindowManager.LayoutParams::class.java
            val privateFlagsField = lpClass.getField("privateFlags")
            var cur = privateFlagsField.getInt(params)

            // 1. PRIVATE_FLAG_IS_ROUNDED_CORNERS_OVERLAY (0x00100000 on Android 10-15)
            val roundedCornersFlag = try {
                lpClass.getField("PRIVATE_FLAG_IS_ROUNDED_CORNERS_OVERLAY").getInt(null)
            } catch (_: Throwable) {
                0x00100000
            }
            cur = cur or roundedCornersFlag

            // 2. PRIVATE_FLAG_TRUSTED_OVERLAY (Android 12+) so touches are never blocked
            try {
                val trustedFlag = lpClass.getField("PRIVATE_FLAG_TRUSTED_OVERLAY").getInt(null)
                cur = cur or trustedFlag
            } catch (_: Throwable) {
            }

            privateFlagsField.setInt(params, cur)
        } catch (_: Throwable) {
        }
    }

    /**
     * Reinforces eLayerSkipScreenshot directly on the window's SurfaceControl via SurfaceControl.Transaction.
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi")
    private fun applySkipScreenshotToSurface(view: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            val vri = View::class.java.getMethod("getViewRootImpl").invoke(view) ?: return
            val sc = vri.javaClass.getMethod("getSurfaceControl").invoke(vri) as? SurfaceControl ?: return
            if (!sc.isValid) return

            val tx = SurfaceControl.Transaction()
            var applied = false
            try {
                // Android 12+ (API 31+): Transaction.setSkipScreenshot(SurfaceControl, boolean)
                val setSkipMethod = tx.javaClass.getMethod(
                    "setSkipScreenshot",
                    SurfaceControl::class.java,
                    Boolean::class.javaPrimitiveType
                )
                setSkipMethod.invoke(tx, sc, true)
                applied = true
            } catch (_: Throwable) {
            }

            if (!applied) {
                try {
                    // Fallback: Transaction.setFlags(SurfaceControl, int flags, int mask) with SKIP_SCREENSHOT (0x40)
                    val skipFlag = try {
                        SurfaceControl::class.java.getField("SKIP_SCREENSHOT").getInt(null)
                    } catch (_: Throwable) {
                        0x00000040
                    }
                    val setFlagsMethod = tx.javaClass.getMethod(
                        "setFlags",
                        SurfaceControl::class.java,
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType
                    )
                    setFlagsMethod.invoke(tx, sc, skipFlag, skipFlag)
                    applied = true
                } catch (_: Throwable) {
                }
            }

            if (applied) {
                tx.apply()
            }
            tx.close()
        } catch (_: Throwable) {
        }
    }
}
