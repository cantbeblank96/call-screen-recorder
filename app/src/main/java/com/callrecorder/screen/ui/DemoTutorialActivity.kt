package com.callrecorder.screen.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.callrecorder.screen.guide.DeviceGuideActivity
import com.callrecorder.screen.i18n.tr
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Interactive sandbox Demo / Tutorial Mode teaching new users every core feature
 * (Manual / Auto / Replay Buffer recording, Excluded Floating Pill & Space-Saving Mode,
 * Tree-Based Video Groups & Ghost Empty Nodes, Full-Screen Tree Canvas, and Background Media Editing)
 * without touching any real recordings or requiring Shizuku upfront.
 */
class DemoTutorialActivity : AppCompatActivity() {

    companion object {
        private const val TOTAL_STEPS = 6

        fun createIntent(context: Context): Intent = Intent(context, DemoTutorialActivity::class.java)
    }

    private var currentStep = 0
    private var simJob: Job? = null

    private lateinit var tvStepCounter: TextView
    private lateinit var pbSteps: ProgressBar
    private lateinit var contentContainer: LinearLayout
    private lateinit var btnPrev: MaterialButton
    private lateinit var btnNext: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildRootView())
        renderStep()
    }

    override fun onDestroy() {
        simJob?.cancel()
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildRootView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(androidx.core.content.ContextCompat.getColor(this@DemoTutorialActivity, com.callrecorder.screen.R.color.csr_page_bg))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        // Top Demo Mode Banner (Android 15 Edge-to-Edge safe via SystemBarInsets)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        SystemBarInsets.apply(header)
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvBanner = TextView(this).apply {
            text = tr("🎓 演示模式", "🎓 Interactive Demo", "🎓 演示模式")
            setTextColor(Color.WHITE)
            textSize = 17f
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        tvStepCounter = TextView(this).apply {
            text = "1 / $TOTAL_STEPS"
            setTextColor(Color.parseColor("#34D399"))
            textSize = 13f
            paint.isFakeBoldText = true
            setPadding(0, 0, dp(10), 0)
        }
        val btnExit = TextView(this).apply {
            text = tr("退出", "Exit", "退出")
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12.5f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#334155"))
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener { finish() }
        }
        topRow.addView(tvBanner)
        topRow.addView(tvStepCounter)
        topRow.addView(btnExit)

        val tvSafeNote = TextView(this).apply {
            text = tr(
                "模拟演练，不改动真实文件或设置",
                "Safe sandbox walkthrough — won't modify real files or settings",
                "模擬演練，不改動真實檔案或設定"
            )
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            setPadding(0, dp(4), 0, dp(8))
        }
        pbSteps = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = TOTAL_STEPS
            progress = 1
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5))
        }

        header.addView(topRow)
        header.addView(tvSafeNote)
        header.addView(pbSteps)
        root.addView(header)

        // Scrollable Lesson Area
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isFillViewport = true
        }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        scroll.addView(contentContainer)
        root.addView(scroll)

        // Bottom Navigation Bar (Android 15 Edge-to-Edge & Dark Mode safe)
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(androidx.core.content.ContextCompat.getColor(this@DemoTutorialActivity, com.callrecorder.screen.R.color.csr_card_bg))
            setPadding(dp(16), dp(10), dp(16), dp(16))
        }
        SystemBarInsets.apply(null, bottomBar)
        btnPrev = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = tr("上一步", "Previous", "上一步")
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                if (currentStep > 0) {
                    currentStep--
                    renderStep()
                }
            }
        }
        btnNext = MaterialButton(this).apply {
            text = tr("下一步 →", "Next →", "下一步 →")
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1.4f)
            setOnClickListener {
                if (currentStep < TOTAL_STEPS - 1) {
                    currentStep++
                    renderStep()
                } else {
                    Toast.makeText(
                        this@DemoTutorialActivity,
                        tr(
                            "演示学习完成，祝你使用愉快！",
                            "Demo complete! Enjoy CallScreenRecorder.",
                            "演示學習完成，祝你使用愉快！"
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                    finish()
                }
            }
        }
        bottomBar.addView(btnPrev)
        bottomBar.addView(btnNext)
        root.addView(bottomBar)
        return root
    }

    private fun renderStep() {
        simJob?.cancel()
        contentContainer.removeAllViews()
        tvStepCounter.text = "${currentStep + 1} / $TOTAL_STEPS"
        pbSteps.progress = currentStep + 1
        btnPrev.visibility = if (currentStep == 0) View.INVISIBLE else View.VISIBLE
        btnNext.text = if (currentStep == TOTAL_STEPS - 1) {
            tr("开始使用", "Get Started", "開始使用")
        } else {
            tr("下一步 →", "Next →", "下一步 →")
        }

        when (currentStep) {
            0 -> renderLesson1Overview()
            1 -> renderLesson2ReplaySandbox()
            2 -> renderLesson3FloatingAndSpaceSaving()
            3 -> renderLesson4VideoGroupTreeSandbox()
            4 -> renderLesson5BackgroundEditorSandbox()
            5 -> renderLesson6QuickStartChecklist()
        }
    }

    private fun makeCard(): Pair<MaterialCardView, LinearLayout> {
        val card = MaterialCardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = dp(2).toFloat()
            setCardBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        card.addView(inner)
        return card to inner
    }

    private fun addHeading(parent: LinearLayout, title: String, subtitle: String) {
        parent.addView(TextView(this).apply {
            text = title
            textSize = 19f
            setTextColor(Color.parseColor("#0F172A"))
            paint.isFakeBoldText = true
        })
        parent.addView(TextView(this).apply {
            text = subtitle
            textSize = 13f
            setTextColor(Color.parseColor("#475569"))
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(6), 0, dp(12))
        })
    }

    // Lesson 1: Overview
    private fun renderLesson1Overview() {
        addHeading(
            contentContainer,
            tr("1. 欢迎使用通话录屏助手", "1. Welcome to CallScreenRecorder", "1. 歡迎使用通話錄屏助手"),
            tr(
                "专为解决微信/QQ/钉钉等语音通话录屏提示「麦克风被占用」而设计的开源免 Root 工具。",
                "An open-source, root-free recorder built to solve \"Microphone in use\" blocks during VoIP voice & video calls.",
                "專為解決微信/QQ/釘釘等語音通話錄屏提示「麥克風被佔用」而設計的開源免 Root 工具。"
            )
        )
        val items = listOf(
            tr("🎙️ 免 Root 通话双录", "🎙️ Root-Free Call + Screen Recording", "🎙️ 免 Root 通話雙錄") to
                tr(
                    "通过 Shizuku 一次性无线激活，聊微信时同步清晰录下画面与通话语音，拔掉数据线长期有效。",
                    "Activate once wirelessly via Shizuku to capture crisp screen video and call audio simultaneously—stays active even after unplugging.",
                    "透過 Shizuku 一次性無線啟用，通話時同步清晰錄下畫面與通話語音，拔除傳輸線長期有效。"
                ),
            tr("⏪ 像游戏一样「回溯录制」", "⏪ Instant Replay Buffer (Like Gaming)", "⏪ 像遊戲一樣「回溯錄製」") to
                tr(
                    "平时自动静默缓存最近 10 分钟，聊到重点点一下「保存」，前 10 分钟历史画面+语音一并无缝保存！",
                    "Silently buffers the last 10 minutes in memory. Tap Save when something important happens to lock in the past 10 minutes seamlessly!",
                    "平時自動靜默快取最近 10 分鐘，聊到重點點一下「儲存」，前 10 分鐘歷史畫面＋語音一併無縫儲存！"
                ),
            tr("🌳 树状录像组 + 后台剪辑/打码", "🌳 Derivation Trees + Background Editor", "🌳 樹狀錄影組 + 背景剪輯/打碼") to
                tr(
                    "支持后台硬件压缩、提取纯音频、视频剪辑、GPU 区域打码，并以树状录像组与全屏画板清晰管理。",
                    "Hardware compression, audio extraction, video trimming, and GPU privacy blur run in the background—organized neatly in a full-screen tree canvas.",
                    "支援背景硬體壓縮、擷取純音訊、影片剪輯、GPU 區域打碼，並以樹狀錄影組與全螢幕畫板清晰管理。"
                ),
            tr("💚 100% 免费开源 · 零流氓广告", "💚 100% Free & Open Source · Zero Ads", "💚 100% 免費開源 · 零流氓廣告") to
                tr(
                    "所有核心功能完全免费且开源，无水印、不限录制时长、零第三方广告 SDK。",
                    "Every core feature is completely free and open-source: no watermarks, no time limits, and zero third-party ad SDKs.",
                    "所有核心功能完全免費且開源，無浮水印、不限錄製時長、零第三方廣告 SDK。"
                )
        )
        for ((t, desc) in items) {
            val (card, box) = makeCard()
            box.addView(TextView(this).apply {
                text = t
                textSize = 15f
                setTextColor(Color.parseColor("#0F172A"))
                paint.isFakeBoldText = true
            })
            box.addView(TextView(this).apply {
                text = desc
                textSize = 12.5f
                setTextColor(Color.parseColor("#475569"))
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, dp(4), 0, 0)
            })
            contentContainer.addView(card)
        }
    }

    // Lesson 2: Interactive Recording & Replay Buffer Sandbox
    private fun renderLesson2ReplaySandbox() {
        addHeading(
            contentContainer,
            tr("2. 三大录制模式 · 互动演练", "2. Three Recording Modes · Interactive Sandbox", "2. 三大錄製模式 · 互動演練"),
            tr(
                "你可以点击下方模拟按钮，亲自体验「回溯录制（时光机）」如何在不占满手机存储的前提下，随时救回刚才讲到的重点内容！",
                "Tap the simulator below to see how Instant Replay saves important moments retroactively without filling up your storage!",
                "你可以點擊下方模擬按鈕，親自體驗「回溯錄製（時光機）」如何在不佔滿手機儲存空間的前提下，隨時救回剛才講到的重點內容！"
            )
        )

        val (card, box) = makeCard()
        var mode = 2 // 0=Manual, 1=Auto, 2=Replay
        var simSeconds = 0
        var simRunning = false
        var simCommitted = false

        val tvModeDesc = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#334155"))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(8), 0, dp(10))
        }

        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val modeNames = listOf(
            tr("手动录制", "Manual", "手動錄製"),
            tr("自动全量", "Auto", "自動全量"),
            tr("回溯录制 ★", "Replay ★", "回溯錄製 ★")
        )
        val modeBtns = mutableListOf<MaterialButton>()

        fun refreshModeDesc() {
            tvModeDesc.text = when (mode) {
                0 -> tr(
                    "▶ 手动模式：随时点「开始录屏」立刻录制，录制中支持暂停/继续，点停止即保存到录像库。",
                    "▶ Manual Mode: Tap Start to record anytime with Pause/Resume support, then tap Stop to save straight to Library.",
                    "▶ 手動模式：隨時點「開始錄屏」立刻錄製，錄製中支援暫停/繼續，點停止即儲存至錄影庫。"
                )
                1 -> tr(
                    "▶ 自动全量模式：开启后台监听后，检测到微信（或任意语音软件）接通通话自动开录，挂断自动保存。",
                    "▶ Auto Mode: Background call monitoring starts recording automatically when a VoIP call connects and saves on hangup.",
                    "▶ 自動全量模式：開啟背景監聽後，偵測到微信（或任意語音軟體）接通通話自動開錄，掛斷自動儲存。"
                )
                else -> tr(
                    "▶ 回溯模式（推荐）：通话接通后仅静默循环缓存最近 N 分钟（可设 1~30 分钟）。聊到重点点一下悬浮球「保存」，立刻把前 N 分钟历史内容与后续通话完整拼合；若忘了点直接挂断，也会弹窗提醒是否保留！",
                    "▶ Instant Replay (Recommended): Silently loops the last N minutes (1–30 min) during calls. Tap Save on the floating pill to stitch the past N minutes with the rest of the call—and if you hang up without tapping Save, a prompt asks whether to keep it!",
                    "▶ 回溯模式（推薦）：通話接通後僅靜默循環快取最近 N 分鐘（可設 1~30 分鐘）。聊到重點點一下懸浮球「儲存」，立刻把前 N 分鐘歷史內容與後續通話完整拼合；若忘了點直接掛斷，也會彈窗提醒是否保留！"
                )
            }
            modeBtns.forEachIndexed { idx, b ->
                b.alpha = if (idx == mode) 1.0f else 0.55f
            }
        }

        modeNames.forEachIndexed { idx, label ->
            val b = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = label
                textSize = 11.5f
                minWidth = 0
                setPadding(dp(4), 0, dp(4), 0)
                layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                    if (idx < 2) marginEnd = dp(6)
                }
                setOnClickListener {
                    mode = idx
                    refreshModeDesc()
                }
            }
            modeBtns.add(b)
            modeRow.addView(b)
        }
        box.addView(modeRow)
        box.addView(tvModeDesc)
        refreshModeDesc()

        // Simulated floating pill preview
        val pillBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = dp(24).toFloat()
            }
        }
        val tvPillStatus = TextView(this).apply {
            text = tr(
                "● 待命中 · 点击下方开始模拟演练",
                "● Ready · Tap below to simulate a call",
                "● 待命中 · 點擊下方開始模擬演練"
            )
            setTextColor(Color.WHITE)
            textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSimSave = TextView(this).apply {
            text = tr("保存前10分", "Save Last 10m", "儲存前10分")
            setTextColor(Color.WHITE)
            textSize = 11.5f
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#10B981"))
                cornerRadius = dp(14).toFloat()
            }
            visibility = View.GONE
        }
        pillBox.addView(tvPillStatus)
        pillBox.addView(btnSimSave)
        box.addView(pillBox)

        val tvSimFeedback = TextView(this).apply {
            text = tr(
                "提示：点击下方按钮模拟一次微信通话中的悬浮球操作。",
                "Tip: Tap the button below to test the floating pill during a simulated call.",
                "提示：點擊下方按鈕模擬一次微信通話中的懸浮球操作。"
            )
            textSize = 12f
            setTextColor(Color.parseColor("#0D9488"))
            setPadding(0, dp(10), 0, dp(8))
        }
        box.addView(tvSimFeedback)

        val btnStartSim = MaterialButton(this).apply {
            text = tr("📞 模拟微信通话开始", "📞 Simulate Incoming Call", "📞 模擬微信通話開始")
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42))
        }
        btnSimSave.setOnClickListener {
            simCommitted = true
            btnSimSave.visibility = View.GONE
            tvSimFeedback.text = tr(
                "✅ 已锁定保存！刚才缓存的历史内容 + 接下来直到挂断的全部音视频都会完整拼合保存到录像库。",
                "✅ Replay locked! The buffered past + everything until hangup will be seamlessly stitched and saved to Library.",
                "✅ 已鎖定儲存！剛才快取的歷史內容＋接下來直到掛斷的全部影音都會完整拼合儲存至錄影庫。"
            )
        }
        btnStartSim.setOnClickListener {
            if (!simRunning) {
                simRunning = true
                simCommitted = false
                simSeconds = 0
                btnStartSim.text = tr("📵 模拟挂断通话", "📵 Simulate Hang Up", "📵 模擬掛斷通話")
                btnSimSave.visibility = if (mode == 2) View.VISIBLE else View.GONE
                tvSimFeedback.text = if (mode == 2) {
                    tr(
                        "⏳ 正在后台静默循环缓存… 你可以假装此刻聊到了重点，试着点上面绿色的「保存前10分」！",
                        "⏳ Silently buffering in background… Pretend something important just happened and tap the green \"Save Last 10m\" button above!",
                        "⏳ 正在背景靜默循環快取… 你可以假裝此刻聊到了重點，試著點上方綠色的「儲存前10分」！"
                    )
                } else {
                    tr("🔴 模拟实时音视频双录中…", "🔴 Simulating real-time video + call audio recording…", "🔴 模擬即時影音雙錄中…")
                }
                simJob?.cancel()
                simJob = lifecycleScope.launch {
                    while (isActive && simRunning) {
                        val tag = when {
                            mode != 2 -> tr("🔴 录制中", "🔴 Recording", "🔴 錄製中")
                            simCommitted -> tr("🟢 已锁定保存", "🟢 Saving Locked", "🟢 已鎖定儲存")
                            else -> tr("🔵 回溯缓存中", "🔵 Buffering", "🔵 回溯快取中")
                        }
                        tvPillStatus.text = "$tag  ${String.format("%02d:%02d", simSeconds / 60, simSeconds % 60)}"
                        delay(1000L)
                        simSeconds++
                    }
                }
            } else {
                simRunning = false
                simJob?.cancel()
                btnStartSim.text = tr("📞 再次模拟微信通话", "📞 Simulate Another Call", "📞 再次模擬微信通話")
                btnSimSave.visibility = View.GONE
                tvPillStatus.text = tr("⏹ 模拟通话已结束", "⏹ Simulated Call Ended", "⏹ 模擬通話已結束")
                tvSimFeedback.text = if (mode == 2 && !simCommitted) {
                    tr(
                        "💡 刚才你没点「保存」就直接挂断了！真实使用时会弹出二次确认框问你「保存还是丢弃」，绝不误删重要对话！",
                        "💡 You hung up without tapping Save! In real use, a confirmation prompt asks whether to Save or Discard so nothing important is ever lost.",
                        "💡 剛才你沒點「儲存」就直接掛斷了！真實使用時會彈出二次確認框問你「儲存還是丟棄」，絕不誤刪重要對話！"
                    )
                } else {
                    tr(
                        "🎉 模拟成片已自动存入「录像库」与系统相册！",
                        "🎉 Simulated recording automatically saved to Library & Gallery!",
                        "🎉 模擬成片已自動存入「錄影庫」與系統相簿！"
                    )
                }
            }
        }
        box.addView(btnStartSim)
        contentContainer.addView(card)
    }

    // Lesson 3: Floating Pill Exclusion & Space-Saving Mode
    private fun renderLesson3FloatingAndSpaceSaving() {
        addHeading(
            contentContainer,
            tr("3. 悬浮球防入画 & 省空间通话模式", "3. Hidden Floating Pill & Space-Saving Mode", "3. 懸浮球防入畫 & 省空間通話模式"),
            tr(
                "按需调节两个实用开关，兼顾画面干净与手机存储空间：",
                "Try both interactive toggles to balance a clean video frame with phone storage:",
                "依需求調整兩個實用開關，兼顧畫面乾淨與手機儲存空間："
            )
        )

        val pillHiddenDesc = tr(
            "📱 你的手机屏：看得到悬浮球，随时可点暂停/停止\n🎬 导出成片里：悬浮球完全隐身（无黑块）！",
            "📱 On your screen: Pill stays visible for instant Pause/Stop\n🎬 In saved video: Pill is 100% invisible (zero black box)!",
            "📱 你的手機螢幕：看得到懸浮球，隨時可點暫停/停止\n🎬 匯出成片裡：懸浮球完全隱身（無黑塊）！"
        )
        val pillVisibleDesc = tr(
            "📱 你的手机屏：看得到悬浮球\n🎬 导出成片里：悬浮球会随屏幕一起录进视频中",
            "📱 On your screen: Floating pill is visible\n🎬 In saved video: Pill is captured inside the recording",
            "📱 你的手機螢幕：看得到懸浮球\n🎬 匯出成片裡：懸浮球會隨螢幕一起錄進影片中"
        )

        // Interactive Card A: Floating Pill Exclusion
        val (cardA, boxA) = makeCard()
        val tvFloatPreview = TextView(this).apply {
            text = pillHiddenDesc
            textSize = 12.5f
            setTextColor(Color.parseColor("#047857"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#ECFDF5"))
                cornerRadius = dp(10).toFloat()
            }
        }
        val swFloat = MaterialSwitch(this).apply {
            text = tr(
                "将悬浮球录进视频画面（默认关闭）",
                "Capture floating pill in video (OFF by default)",
                "將懸浮球錄進影片畫面（預設關閉）"
            )
            isChecked = false
            setOnCheckedChangeListener { _, checked ->
                tvFloatPreview.text = if (checked) pillVisibleDesc else pillHiddenDesc
            }
        }
        boxA.addView(swFloat)
        boxA.addView(tvFloatPreview)
        contentContainer.addView(cardA)

        val normalModeDesc = tr(
            "当前模拟：常规高清模式（720P 30FPS）\n15 分钟通话 ≈ 500 MB\n\n当手机剩余空间不足 10 GB 时，启动会自动提醒开启省空间模式或前往录像库一键压缩。",
            "Current simulation: Standard HD (720P · 30FPS)\n15-min call ≈ 500 MB\n\nWhen free storage drops below 10 GB, the app automatically suggests Space-Saving Mode or one-tap compression.",
            "目前模擬：常規高畫質模式（720P 30FPS）\n15 分鐘通話 ≈ 500 MB\n\n當手機剩餘空間不足 10 GB 時，啟動會自動提醒開啟省空間模式或前往錄影庫一鍵壓縮。"
        )
        val compactModeDesc = tr(
            "✨ 省空间通话模式（720P · 15FPS · VBR 低码率）\n15 分钟通话仅约 150~200 MB（体积缩减至约 1/3）！\n若同时开启 H.265 编码还能再省 35%~50%。",
            "✨ Space-Saving Call Mode (720P · 15FPS · Smart VBR)\n15-min call ≈ 150–200 MB (~1/3 the file size)!\nPair with H.265 (HEVC) to save another 35%–50%.",
            "✨ 省空間通話模式（720P · 15FPS · VBR 低位元率）\n15 分鐘通話僅約 150~200 MB（體積縮減至約 1/3）！\n若同時開啟 H.265 編碼還能再省 35%~50%。"
        )

        // Interactive Card B: Space-Saving Call Mode
        val (cardB, boxB) = makeCard()
        val tvSizeCompare = TextView(this).apply {
            text = normalModeDesc
            textSize = 12.5f
            setTextColor(Color.parseColor("#334155"))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(6), 0, 0)
        }
        val swCompact = MaterialSwitch(this).apply {
            text = tr(
                "体验切换：省空间通话模式（设置页可手动开启）",
                "Try toggle: Space-Saving Call Mode (available in Settings)",
                "體驗切換：省空間通話模式（設定頁可手動開啟）"
            )
            isChecked = false
            setOnCheckedChangeListener { _, checked ->
                tvSizeCompare.text = if (checked) compactModeDesc else normalModeDesc
            }
        }
        boxB.addView(swCompact)
        boxB.addView(tvSizeCompare)
        contentContainer.addView(cardB)
    }

    // Lesson 4: Video Group Tree & Empty Node Interactive Sandbox + Full-Screen Canvas Demo
    private fun renderLesson4VideoGroupTreeSandbox() {
        addHeading(
            contentContainer,
            tr("4. 树状录像组管理 & 全屏看树画板", "4. Video Group Trees & Full-Screen Canvas", "4. 樹狀錄影組管理 & 全螢幕看樹畫板"),
            tr(
                "压缩、剪辑、打码、提取纯音频后的新文件会自动挂载为原文件的子节点。试试下面的交互沙箱，理解「空节点保护」与「全屏画板」：",
                "Compressed, trimmed, blurred, or audio-only exports attach automatically as child nodes. Try the sandbox below to see Ghost Node protection and the full-screen canvas:",
                "壓縮、剪輯、打碼、擷取純音訊後的新檔案會自動掛載為原檔案的子節點。試試下方的互動沙箱，了解「空節點保護」與「全螢幕畫板」："
            )
        )

        val (card, box) = makeCard()
        var rootDeleted = false
        var childDeleted = false

        val tvTreeVisual = TextView(this).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Color.parseColor("#1E293B"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F1F5F9"))
                cornerRadius = dp(10).toFloat()
            }
        }
        val tvTreeTip = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#2563EB"))
            setPadding(0, dp(8), 0, dp(8))
        }
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnDelRoot = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginEnd = dp(6) }
        }
        val btnDelChild = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
        }

        fun refreshSandbox() {
            tvTreeVisual.text = buildString {
                if (!rootDeleted) {
                    append(
                        tr(
                            "[🎬 原片] 微信沟通.mp4 (480 MB)\n",
                            "[🎬 Original] TeamCall.mp4 (480 MB)\n",
                            "[🎬 原片] 微信溝通.mp4 (480 MB)\n"
                        )
                    )
                } else {
                    append(
                        tr(
                            "[⬜ 空节点] 微信沟通.mp4 (原文件已删)\n",
                            "[⬜ Ghost Node] TeamCall.mp4 (deleted)\n",
                            "[⬜ 空節點] 微信溝通.mp4 (原檔已刪)\n"
                        )
                    )
                }
                if (!childDeleted) {
                    append(
                        tr(
                            "  └─ [🗜️ 压缩] 微信沟通_H265.mp4 (130 MB)",
                            "  └─ [🗜️ Compressed] TeamCall_H265.mp4 (130 MB)",
                            "  └─ [🗜️ 壓縮] 微信溝通_H265.mp4 (130 MB)"
                        )
                    )
                } else {
                    append(
                        tr(
                            "  （已无子节点，可彻底删除上方空节点）",
                            "  (No children left — ghost node can now be removed)",
                            "  （已無子節點，可徹底刪除上方空節點）"
                        )
                    )
                }
            }
            btnDelRoot.text = if (!rootDeleted) {
                tr("① 模拟删除原片文件", "① Delete Original", "① 模擬刪除原片檔案")
            } else {
                tr("重置沙箱", "Reset Sandbox", "重設沙箱")
            }
            btnDelChild.text = if (!childDeleted) {
                tr("② 模拟删除压缩子节点", "② Delete Child", "② 模擬刪除壓縮子節點")
            } else {
                tr("子节点已删 ✓", "Child Deleted ✓", "子節點已刪 ✓")
            }
            btnDelChild.isEnabled = !childDeleted
            tvTreeTip.text = when {
                !rootDeleted && !childDeleted -> tr(
                    "👉 试着先点「① 模拟删除原片文件」，观察原片如何变成空节点而不丢弃子节点！",
                    "👉 Tap \"① Delete Original\" to see how the parent becomes a Ghost Node while preserving its child file!",
                    "👉 試著先點「① 模擬刪除原片檔案」，觀察原片如何變成空節點而不丟棄子節點！"
                )
                rootDeleted && !childDeleted -> tr(
                    "✨ 看！原片媒体已删省出了 480 MB，但节点保留为【空节点】维系树结构；此时点「② 模拟删除压缩子节点」后才能彻底移除空节点。",
                    "✨ See! Deleting the original freed 480 MB, while a Ghost Node preserves the tree hierarchy. Now tap \"② Delete Child\" to clear the tree.",
                    "✨ 看！原片媒體已刪省出了 480 MB，但節點保留為【空節點】維繫樹狀結構；此時點「② 模擬刪除壓縮子節點」後才能徹底移除空節點。"
                )
                else -> tr(
                    "🎉 所有子节点已清空！现在这个空节点就可以被彻底删除了。点「重置沙箱」可重新体验。",
                    "🎉 All children cleared! The Ghost Node can now be permanently removed. Tap \"Reset Sandbox\" to try again.",
                    "🎉 所有子節點已清空！現在這個空節點就可以被徹底刪除了。點「重設沙箱」可重新體驗。"
                )
            }
        }

        btnDelRoot.setOnClickListener {
            if (!rootDeleted) {
                rootDeleted = true
            } else {
                rootDeleted = false
                childDeleted = false
            }
            refreshSandbox()
        }
        btnDelChild.setOnClickListener {
            childDeleted = true
            refreshSandbox()
        }
        btnRow.addView(btnDelRoot)
        btnRow.addView(btnDelChild)
        box.addView(tvTreeVisual)
        box.addView(tvTreeTip)
        box.addView(btnRow)
        refreshSandbox()

        val btnOpenDemoCanvas = MaterialButton(this).apply {
            text = tr("🗺️ 体验全屏看树画板", "🗺️ Launch Full-Screen Tree Canvas", "🗺️ 體驗全螢幕看樹畫板")
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
                topMargin = dp(12)
            }
            setOnClickListener {
                startActivity(VideoTreeCanvasActivity.createDemoIntent(this@DemoTutorialActivity))
            }
        }
        box.addView(btnOpenDemoCanvas)
        contentContainer.addView(card)
    }

    // Lesson 5: Background Queue (Compress / Trim / Mosaic / Audio)
    private fun renderLesson5BackgroundEditorSandbox() {
        addHeading(
            contentContainer,
            tr("5. 后台压缩 · 剪辑 · GPU 区域打码", "5. Background Compress · Trim · GPU Blur", "5. 背景壓縮 · 剪輯 · GPU 區域打碼"),
            tr(
                "长按录像库中的任意视频或点卡片展开，即可调用全套后期工具；所有处理都在后台队列运行，绝不卡死界面！",
                "Expand or long-press any recording in Library to access the full editor suite. All jobs run smoothly in a background queue!",
                "長按錄影庫中的任意影片或點卡片展開，即可呼叫全套後製工具；所有處理都在背景佇列執行，絕不卡頓介面！"
            )
        )

        val (card, box) = makeCard()
        box.addView(TextView(this).apply {
            text = tr(
                "• 🗜️ 压缩 / 转格式：支持 H.265 720P、H.264 720P/540P，或一键提取纯语音 M4A（1 小时仅约 25 MB）；\n" +
                    "• ✂️ 视频剪辑：拖动双滑块预览帧，支持秒级无损剪辑与精确到帧剪辑；\n" +
                    "• 🔲 区域打码：全屏手指画框（最多 12 处），支持马赛克像素块与纯黑隐私遮挡，GPU 硬件加速渲染；\n" +
                    "• 🔍 相册级搜索与分组：顶部支持按文件名、#标签、日期实时检索，自动按今天/昨天/年月分组。",
                "• 🗜️ Compress / Convert: Hardware H.265 720P, H.264 720P/540P, or one-tap M4A audio extraction (~25 MB/hour).\n" +
                    "• ✂️ Video Trimmer: Dual-handle timeline scrubbing with instant lossless cut or frame-accurate trim.\n" +
                    "• 🔲 GPU Privacy Blur: Draw up to 12 custom boxes on screen with pixel mosaic or solid black redaction, hardware-accelerated on GPU.\n" +
                    "• 🔍 Smart Library Search: Instant filter by filename, #tag, or date, auto-grouped by Today / Yesterday / Month.",
                "• 🗜️ 壓縮 / 轉格式：支援 H.265 720P、H.264 720P/540P，或一鍵擷取純語音 M4A（1 小時僅約 25 MB）；\n" +
                    "• ✂️ 影片剪輯：拖曳雙滑桿預覽影格，支援秒級無損剪輯與精確到影格剪輯；\n" +
                    "• 🔲 區域打碼：全螢幕手指畫框（最多 12 處），支援馬賽克像素塊與純黑隱私遮蔽，GPU 硬體加速渲染；\n" +
                    "• 🔍 相簿級搜尋與分組：頂部支援依檔名、#標籤、日期即時檢索，自動按今天/昨天/年月分組。"
            )
            textSize = 12.5f
            setTextColor(Color.parseColor("#334155"))
            setLineSpacing(dp(4).toFloat(), 1f)
        })

        val tvBgDemo = TextView(this).apply {
            text = tr("后台队列演示：空闲", "Background Queue: Idle", "背景佇列演示：閒置")
            textSize = 12.5f
            setTextColor(Color.parseColor("#047857"))
            setPadding(0, dp(12), 0, dp(4))
        }
        val pbDemo = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        val btnSimBg = MaterialButton(this).apply {
            text = tr("⚙️ 体验模拟后台压缩进度", "⚙️ Simulate Background Compression", "⚙️ 體驗模擬背景壓縮進度")
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply {
                topMargin = dp(8)
            }
            setOnClickListener {
                isEnabled = false
                simJob?.cancel()
                simJob = lifecycleScope.launch {
                    for (p in 0..100 step 10) {
                        pbDemo.progress = p
                        tvBgDemo.text = tr(
                            "⚙️ 后台处理中：H.265 压缩 ($p%) · 此时你可自由切换页面",
                            "⚙️ Processing: H.265 Compress ($p%) · You can browse freely",
                            "⚙️ 背景處理中：H.265 壓縮 ($p%) · 此時你可自由切換頁面"
                        )
                        delay(180L)
                    }
                    tvBgDemo.text = tr(
                        "✅ 模拟后台压缩完成（480 MB → 128 MB，省 73.3%），已自动挂载为子节点！",
                        "✅ Done! 480 MB → 128 MB (-73.3%), auto-attached as a child node!",
                        "✅ 模擬背景壓縮完成（480 MB → 128 MB，省 73.3%），已自動掛載為子節點！"
                    )
                    isEnabled = true
                }
            }
        }
        box.addView(tvBgDemo)
        box.addView(pbDemo)
        box.addView(btnSimBg)
        contentContainer.addView(card)
    }

    // Lesson 6: Quick Start Checklist
    private fun renderLesson6QuickStartChecklist() {
        addHeading(
            contentContainer,
            tr("6. 准备就绪！两步开启通话录屏", "6. Ready to Go! Start Recording in 2 Steps", "6. 準備就緒！兩步開啟通話錄屏"),
            tr(
                "你已经掌握了全部核心玩法！随时可在「我的 → 演示模式与新手教程」重新打开本演示。",
                "You've mastered every core feature! Reopen this interactive demo anytime from \"Me → Interactive Demo\".",
                "你已經掌握了全部核心玩法！隨時可在「我的 → 演示模式」重新開啟本演示。"
            )
        )

        val (card, box) = makeCard()
        box.addView(TextView(this).apply {
            text = tr(
                "第 1 步：激活 Shizuku（免 Root 关键桥梁）\n" +
                    "点击下方「打开本机专属配置向导」，按你手机品牌对应的分步图解完成无线激活（拔线不掉线）。\n\n" +
                    "第 2 步：回到「录制」页选择模式\n" +
                    "推荐日常开启「回溯录制」或「自动全量录制」，并授予悬浮窗权限，微信来电自动护航！",
                "Step 1: Activate Shizuku (Root-Free Bridge)\n" +
                    "Tap \"Open Device Setup Guide\" below and follow the tailored step-by-step instructions for your phone brand.\n\n" +
                    "Step 2: Pick Your Recording Mode\n" +
                    "Head to the Record tab, choose Instant Replay or Auto Mode, grant overlay permission, and your VoIP calls are covered!",
                "第 1 步：啟用 Shizuku（免 Root 關鍵橋樑）\n" +
                    "點擊下方「開啟本機設定精靈」，依照你手機品牌對應的分步圖解完成無線啟用（拔線不斷線）。\n\n" +
                    "第 2 步：回到「錄製」頁選擇模式\n" +
                    "推薦日常開啟「回溯錄製」或「自動全量錄製」，並授予懸浮窗權限，微信來電自動護航！"
            )
            textSize = 13f
            setTextColor(Color.parseColor("#334155"))
            setLineSpacing(dp(4).toFloat(), 1f)
        })

        val btnGuide = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = tr("打开本机配置向导", "Open Device Setup Guide", "開啟本機設定精靈")
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
                topMargin = dp(14)
            }
            setOnClickListener {
                startActivity(Intent(this@DemoTutorialActivity, DeviceGuideActivity::class.java))
            }
        }
        box.addView(btnGuide)
        contentContainer.addView(card)
    }
}
