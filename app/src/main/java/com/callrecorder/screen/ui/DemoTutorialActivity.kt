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
            text = "🎓 交互式演示模式"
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
            text = "退出"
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
            text = "安全沙箱演练 · 所有操作均为模拟体验，不会改动你的真实视频或设置"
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
            text = "上一步"
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                if (currentStep > 0) {
                    currentStep--
                    renderStep()
                }
            }
        }
        btnNext = MaterialButton(this).apply {
            text = "下一步 →"
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1.4f)
            setOnClickListener {
                if (currentStep < TOTAL_STEPS - 1) {
                    currentStep++
                    renderStep()
                } else {
                    Toast.makeText(this@DemoTutorialActivity, "演示学习完成，祝你使用愉快！", Toast.LENGTH_SHORT).show()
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
        btnNext.text = if (currentStep == TOTAL_STEPS - 1) "🚀 结束演示，开始使用" else "下一步 →"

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
            "1. 欢迎使用通话录屏助手",
            "专为解决微信/QQ/钉钉等语音通话录屏提示「麦克风被占用」而设计的开源免 Root 工具。"
        )
        val items = listOf(
            "🎙️ 免 Root 通话双录" to "通过 Shizuku 一次性无线激活，聊微信时同步清晰录下画面与通话语音，拔掉数据线长期有效。",
            "⏪ 像游戏一样「回溯录制」" to "平时自动静默缓存最近 10 分钟，聊到重点点一下「保存」，前 10 分钟历史画面+语音一并无缝保存！",
            "🌳 树状录像组 + 后台剪辑/打码" to "支持后台硬件压缩、提取纯音频、视频剪辑、GPU 区域打码，并以树状录像组与全屏画板清晰管理。",
            "💚 100% 免费开源 · 零流氓广告" to "所有核心功能完全免费且开源，无水印、不限录制时长、零第三方广告 SDK。"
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
            "2. 三大录制模式 · 互动演练",
            "你可以点击下方模拟按钮，亲自体验「回溯录制（时光机）」如何在不占满手机存储的前提下，随时救回刚才讲到的重点内容！"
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
        val modeNames = listOf("手动录制", "自动全量", "回溯录制 ★")
        val modeBtns = mutableListOf<MaterialButton>()

        fun refreshModeDesc() {
            tvModeDesc.text = when (mode) {
                0 -> "▶ 手动模式：随时点「开始录屏」立刻录制，录制中支持暂停/继续，点停止即保存到录像库。"
                1 -> "▶ 自动全量模式：开启后台监听后，检测到微信（或任意语音软件）接通通话自动开录，挂断自动保存。"
                else -> "▶ 回溯模式（推荐）：通话接通后仅静默循环缓存最近 N 分钟（可设 1~30 分钟）。聊到重点点一下悬浮球「保存」，立刻把前 N 分钟历史内容与后续通话完整拼合；若忘了点直接挂断，也会弹窗提醒是否保留！"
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
            text = "● 待命中 · 点击下方开始模拟演练"
            setTextColor(Color.WHITE)
            textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSimSave = TextView(this).apply {
            text = "保存前10分"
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
            text = "提示：点击下方按钮模拟一次微信通话中的悬浮球操作。"
            textSize = 12f
            setTextColor(Color.parseColor("#0D9488"))
            setPadding(0, dp(10), 0, dp(8))
        }
        box.addView(tvSimFeedback)

        val btnStartSim = MaterialButton(this).apply {
            text = "📞 模拟微信通话开始"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42))
        }
        btnSimSave.setOnClickListener {
            simCommitted = true
            btnSimSave.visibility = View.GONE
            tvSimFeedback.text = "✅ 已锁定保存！刚才缓存的历史内容 + 接下来直到挂断的全部音视频都会完整拼合保存到录像库。"
        }
        btnStartSim.setOnClickListener {
            if (!simRunning) {
                simRunning = true
                simCommitted = false
                simSeconds = 0
                btnStartSim.text = "📵 模拟挂断通话"
                btnSimSave.visibility = if (mode == 2) View.VISIBLE else View.GONE
                tvSimFeedback.text = if (mode == 2) {
                    "⏳ 正在后台静默循环缓存… 你可以假装此刻聊到了重点，试着点上面绿色的「保存前10分」！"
                } else {
                    "🔴 模拟实时音视频双录中…"
                }
                simJob?.cancel()
                simJob = lifecycleScope.launch {
                    while (isActive && simRunning) {
                        val tag = when {
                            mode != 2 -> "🔴 录制中"
                            simCommitted -> "🟢 已锁定保存"
                            else -> "🔵 回溯缓存中"
                        }
                        tvPillStatus.text = "$tag  ${String.format("%02d:%02d", simSeconds / 60, simSeconds % 60)}"
                        delay(1000L)
                        simSeconds++
                    }
                }
            } else {
                simRunning = false
                simJob?.cancel()
                btnStartSim.text = "📞 再次模拟微信通话"
                btnSimSave.visibility = View.GONE
                tvPillStatus.text = "⏹ 模拟通话已结束"
                tvSimFeedback.text = if (mode == 2 && !simCommitted) {
                    "💡 刚才你没点「保存」就直接挂断了！真实使用时会弹出二次确认框问你「保存还是丢弃」，绝不误删重要对话！"
                } else {
                    "🎉 模拟成片已自动存入「录像库」与系统相册！"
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
            "3. 悬浮球防入画 & 省空间通话模式",
            "按需调节两个实用开关，兼顾画面干净与手机存储空间："
        )

        // Interactive Card A: Floating Pill Exclusion
        val (cardA, boxA) = makeCard()
        val tvFloatPreview = TextView(this).apply {
            text = "📱 你的手机屏：看得到悬浮球，随时可点暂停/停止\n🎬 导出成片里：悬浮球完全隐身（无黑块）！"
            textSize = 12.5f
            setTextColor(Color.parseColor("#047857"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#ECFDF5"))
                cornerRadius = dp(10).toFloat()
            }
        }
        val swFloat = MaterialSwitch(this).apply {
            text = "将悬浮球录进视频画面（默认关闭）"
            isChecked = false
            setOnCheckedChangeListener { _, checked ->
                tvFloatPreview.text = if (checked) {
                    "📱 你的手机屏：看得到悬浮球\n🎬 导出成片里：悬浮球会随屏幕一起录进视频中"
                } else {
                    "📱 你的手机屏：看得到悬浮球，随时可点暂停/停止\n🎬 导出成片里：悬浮球完全隐身（无黑块）！"
                }
            }
        }
        boxA.addView(swFloat)
        boxA.addView(tvFloatPreview)
        contentContainer.addView(cardA)

        // Interactive Card B: Space-Saving Call Mode
        val (cardB, boxB) = makeCard()
        val tvSizeCompare = TextView(this).apply {
            text = "当前模拟：常规高清模式（720P 30FPS）\n15 分钟通话 ≈ 500 MB\n\n当手机剩余空间不足 10 GB 时，启动会自动提醒开启省空间模式或前往录像库一键压缩。"
            textSize = 12.5f
            setTextColor(Color.parseColor("#334155"))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(6), 0, 0)
        }
        val swCompact = MaterialSwitch(this).apply {
            text = "体验切换：省空间通话模式（设置页可手动开启）"
            isChecked = false
            setOnCheckedChangeListener { _, checked ->
                tvSizeCompare.text = if (checked) {
                    "✨ 省空间通话模式（720P · 15FPS · VBR 低码率）\n15 分钟通话仅约 150~200 MB（体积缩减至约 1/3）！\n若同时开启 H.265 编码还能再省 35%~50%。"
                } else {
                    "当前模拟：常规高清模式（720P 30FPS）\n15 分钟通话 ≈ 500 MB\n\n当手机剩余空间不足 10 GB 时，启动会自动提醒开启省空间模式或前往录像库一键压缩。"
                }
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
            "4. 树状录像组管理 & 全屏看树画板",
            "压缩、剪辑、打码、提取纯音频后的新文件会自动挂载为原文件的子节点。试试下面的交互沙箱，理解「空节点保护」与「全屏画板」："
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
                    append("[🎬 原片] 微信沟通.mp4 (480 MB)\n")
                } else {
                    append("[⬜ 空节点] 微信沟通.mp4 (原文件已删)\n")
                }
                if (!childDeleted) {
                    append("  └─ [🗜️ 压缩] 微信沟通_H265.mp4 (130 MB)")
                } else {
                    append("  （已无子节点，可彻底删除上方空节点）")
                }
            }
            btnDelRoot.text = if (!rootDeleted) "① 模拟删除原片文件" else "重置沙箱"
            btnDelChild.text = if (!childDeleted) "② 模拟删除压缩子节点" else "子节点已删 ✓"
            btnDelChild.isEnabled = !childDeleted
            tvTreeTip.text = when {
                !rootDeleted && !childDeleted -> "👉 试着先点「① 模拟删除原片文件」，观察原片如何变成空节点而不丢弃子节点！"
                rootDeleted && !childDeleted -> "✨ 看！原片媒体已删省出了 480 MB，但节点保留为【空节点】维系树结构；此时点「② 模拟删除压缩子节点」后才能彻底移除空节点。"
                else -> "🎉 所有子节点已清空！现在这个空节点就可以被彻底删除了。点「重置沙箱」可重新体验。"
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
            text = "🗺️ 立即体验「全屏看树画板」（支持拖动/双指缩放）"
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
            "5. 后台压缩 · 剪辑 · GPU 区域打码",
            "长按录像库中的任意视频或点卡片展开，即可调用全套后期工具；所有处理都在后台队列运行，绝不卡死界面！"
        )

        val (card, box) = makeCard()
        box.addView(TextView(this).apply {
            text = "• 🗜️ 压缩 / 转格式：支持 H.265 720P、H.264 720P/540P，或一键提取纯语音 M4A（1 小时仅约 25 MB）；\n" +
                "• ✂️ 视频剪辑：拖动双滑块预览帧，支持秒级无损剪辑与精确到帧剪辑；\n" +
                "• 🔲 区域打码：全屏手指画框（最多 12 处），支持马赛克像素块与纯黑隐私遮挡，GPU 硬件加速渲染；\n" +
                "• 🔍 相册级搜索与分组：顶部支持按文件名、#标签、日期实时检索，自动按今天/昨天/年月分组。"
            textSize = 12.5f
            setTextColor(Color.parseColor("#334155"))
            setLineSpacing(dp(4).toFloat(), 1f)
        })

        val tvBgDemo = TextView(this).apply {
            text = "后台队列演示：空闲"
            textSize = 12.5f
            setTextColor(Color.parseColor("#047857"))
            setPadding(0, dp(12), 0, dp(4))
        }
        val pbDemo = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        val btnSimBg = MaterialButton(this).apply {
            text = "⚙️ 体验模拟后台压缩进度"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply {
                topMargin = dp(8)
            }
            setOnClickListener {
                isEnabled = false
                simJob?.cancel()
                simJob = lifecycleScope.launch {
                    for (p in 0..100 step 10) {
                        pbDemo.progress = p
                        tvBgDemo.text = "⚙️ 后台处理中：H.265 压缩 ($p%) · 此时你可自由切换页面"
                        delay(180L)
                    }
                    tvBgDemo.text = "✅ 模拟后台压缩完成（480 MB → 128 MB，省 73.3%），已自动挂载为子节点！"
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
            "6. 准备就绪！两步开启通话录屏",
            "你已经掌握了全部核心玩法！随时可在「我的 → 演示模式与新手教程」重新打开本演示。"
        )

        val (card, box) = makeCard()
        box.addView(TextView(this).apply {
            text = "第 1 步：激活 Shizuku（免 Root 关键桥梁）\n" +
                "点击下方「打开本机专属配置向导」，按你手机品牌对应的分步图解完成无线激活（拔线不掉线）。\n\n" +
                "第 2 步：回到「录制」页选择模式\n" +
                "推荐日常开启「回溯录制」或「自动全量录制」，并授予悬浮窗权限，微信来电自动护航！"
            textSize = 13f
            setTextColor(Color.parseColor("#334155"))
            setLineSpacing(dp(4).toFloat(), 1f)
        })

        val btnGuide = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "🛠️ 打开本机专属 Shizuku 配置向导"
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
