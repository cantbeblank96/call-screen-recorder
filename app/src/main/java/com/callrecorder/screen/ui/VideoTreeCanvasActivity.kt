package com.callrecorder.screen.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.callrecorder.screen.mux.MediaProcessJob
import com.callrecorder.screen.mux.MediaProcessService
import com.callrecorder.screen.mux.MediaProcessStateHolder
import com.callrecorder.screen.mux.ProcessJobKind
import com.callrecorder.screen.mux.TranscodePreset
import com.callrecorder.screen.recorder.AppSettings
import com.callrecorder.screen.recorder.DeleteNodeOutcome
import com.callrecorder.screen.recorder.GallerySaver
import com.callrecorder.screen.recorder.NodeOpType
import com.callrecorder.screen.recorder.VideoGroup
import com.callrecorder.screen.recorder.VideoMetaStore
import com.callrecorder.screen.recorder.VideoNode
import com.callrecorder.screen.recorder.VideoTreeStore
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen interactive pan & pinch-to-zoom Tree Canvas for viewing and operating on deep
 * or multi-branch Video Group derivative trees (supports vertical & horizontal tree layouts,
 * fit-to-screen, tap-to-act on any node, and live refresh as background tasks finish).
 */
class VideoTreeCanvasActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_ROOT_NODE_ID = "extra_root_node_id"
        private const val EXTRA_DEMO_MODE = "extra_demo_mode"

        fun createIntent(context: Context, rootNodeId: String): Intent {
            return Intent(context, VideoTreeCanvasActivity::class.java).apply {
                putExtra(EXTRA_ROOT_NODE_ID, rootNodeId)
                putExtra(EXTRA_DEMO_MODE, false)
            }
        }

        fun createDemoIntent(context: Context): Intent {
            return Intent(context, VideoTreeCanvasActivity::class.java).apply {
                putExtra(EXTRA_ROOT_NODE_ID, "demo_root")
                putExtra(EXTRA_DEMO_MODE, true)
            }
        }
    }

    private var rootNodeId: String = ""
    private var isDemoMode: Boolean = false
    private var currentGroup: VideoGroup? = null
    private var lastHandledEventId: Long = 0L

    private lateinit var tvStats: TextView
    private lateinit var tvZoomBadge: TextView
    private lateinit var btnOrientation: TextView
    private lateinit var canvasView: InteractiveTreeCanvasView
    private lateinit var bgProgressBarBox: LinearLayout
    private lateinit var tvBgTitle: TextView
    private lateinit var pbBg: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rootNodeId = intent.getStringExtra(EXTRA_ROOT_NODE_ID).orEmpty()
        isDemoMode = intent.getBooleanExtra(EXTRA_DEMO_MODE, false)
        if (rootNodeId.isBlank() && !isDemoMode) {
            finish()
            return
        }

        setContentView(buildContentView())
        if (!isDemoMode) {
            observeBackgroundProcessor()
        }
        reloadTree(autoFit = true)
    }

    override fun onResume() {
        super.onResume()
        reloadTree(autoFit = false)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildContentView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        fun makeCompactPill(label: String, textColor: Int, bgHex: String = "#334155"): TextView {
            return TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(textColor)
                paint.isFakeBoldText = true
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.parseColor(bgHex))
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.parseColor("#475569"))
                }
            }
        }

        // Clean 2-line Top Toolbar (Android 15 Edge-to-Edge safe via SystemBarInsets)
        val topHeader = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
            setBackgroundColor(Color.parseColor("#1E293B"))
        }
        SystemBarInsets.apply(topHeader)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btnBack = makeCompactPill("← 返回", Color.WHITE).apply {
            setOnClickListener { finish() }
        }

        val tvTitle = TextView(this).apply {
            text = "🗺️ 全屏看树"
            setTextColor(Color.WHITE)
            textSize = 15.5f
            paint.isFakeBoldText = true
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        }

        btnOrientation = makeCompactPill("竖向树", Color.parseColor("#E2E8F0")).apply {
            setOnClickListener {
                canvasView.horizontalLayout = !canvasView.horizontalLayout
                text = if (canvasView.horizontalLayout) "横向树" else "竖向树"
                canvasView.rebuildLayoutAndFit()
            }
        }

        val btnFit = makeCompactPill("适应全屏", Color.parseColor("#34D399")).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            }
            setOnClickListener { canvasView.fitTreeToScreen() }
        }

        topBar.addView(btnBack)
        topBar.addView(tvTitle)
        topBar.addView(btnOrientation)
        topBar.addView(btnFit)
        topHeader.addView(topBar)

        tvStats = TextView(this).apply {
            text = "加载衍生树中…"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            maxLines = 1
            setPadding(dp(2), dp(6), dp(2), 0)
        }
        topHeader.addView(tvStats)
        root.addView(topHeader)

        // Live non-blocking background progress bar (if a task is running)
        bgProgressBarBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#163029"))
            setPadding(dp(14), dp(6), dp(14), dp(8))
            visibility = View.GONE
        }
        tvBgTitle = TextView(this).apply {
            setTextColor(Color.parseColor("#6EE7B7"))
            textSize = 12f
        }
        pbBg = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply {
                topMargin = dp(4)
            }
        }
        bgProgressBarBox.addView(tvBgTitle)
        bgProgressBarBox.addView(pbBg)
        root.addView(bgProgressBarBox)

        // Main Interactive Canvas Container
        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        canvasView = InteractiveTreeCanvasView(
            context = this,
            onZoomChanged = { scale ->
                tvZoomBadge.text = "${(scale * 100).toInt()}%"
            },
            onNodeClicked = { node, childCount ->
                val grp = currentGroup ?: return@InteractiveTreeCanvasView
                showNodeActionSheet(grp, node, childCount)
            }
        ).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        stage.addView(canvasView)

        // Non-overlapping Bottom Bar (left usage hint + right zoom controls)
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#CC0F172A"))
            setPadding(dp(12), dp(8), dp(12), dp(12))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM
            }
        }
        SystemBarInsets.apply(null, bottomBar)
        val hintTv = TextView(this).apply {
            text = "单指拖动 · 双指缩放 · 点节点操作"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        val btnZoomOut = makeCompactPill("−", Color.WHITE).apply {
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener { canvasView.zoomBy(0.8f) }
        }
        tvZoomBadge = TextView(this).apply {
            text = "100%"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11.5f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { canvasView.fitTreeToScreen() }
        }
        val btnZoomIn = makeCompactPill("+", Color.WHITE).apply {
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener { canvasView.zoomBy(1.25f) }
        }
        bottomBar.addView(hintTv)
        bottomBar.addView(btnZoomOut)
        bottomBar.addView(tvZoomBadge)
        bottomBar.addView(btnZoomIn)
        stage.addView(bottomBar)

        root.addView(stage)
        return root
    }

    private fun observeBackgroundProcessor() {
        lifecycleScope.launch {
            MediaProcessStateHolder.state.collectLatest { st ->
                if (st.isRunning) {
                    bgProgressBarBox.visibility = View.VISIBLE
                    tvBgTitle.text = "⚙️ 后台处理中：${st.activeTitle} (${st.progress}%)"
                    pbBg.progress = st.progress
                } else {
                    bgProgressBarBox.visibility = View.GONE
                }
                val done = st.lastCompleted
                if (done != null && done.eventId != lastHandledEventId) {
                    lastHandledEventId = done.eventId
                    reloadTree(autoFit = false)
                    Toast.makeText(
                        this@VideoTreeCanvasActivity,
                        if (done.ok) "✅ ${done.title}，画板已自动刷新" else done.summary,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun reloadTree(autoFit: Boolean) {
        if (isDemoMode) {
            val demo = buildDemoVideoGroup()
            currentGroup = demo
            tvStats.text = "🎓 演示树 · 共 ${demo.totalNodeCount} 节点 · 深度 ${demo.maxDepth + 1} 层（拖动/双指缩放体验）"
            canvasView.setGroup(demo, autoFit)
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val grp = VideoTreeStore.getGroupByRootId(applicationContext, rootNodeId)
            withContext(Dispatchers.Main) {
                if (grp == null) {
                    Toast.makeText(this@VideoTreeCanvasActivity, "该录像组已全部删除", Toast.LENGTH_SHORT).show()
                    finish()
                    return@withContext
                }
                currentGroup = grp
                val totalMb = grp.totalLiveSizeBytes / (1024.0 * 1024.0)
                tvStats.text = "共 ${grp.totalNodeCount} 个节点 · 深度 ${grp.maxDepth + 1} 层 · 占用 %.1f MB".format(totalMb)
                canvasView.setGroup(grp, autoFit)
            }
        }
    }

    private fun showNodeActionSheet(group: VideoGroup, node: VideoNode, childCount: Int) {
        if (isDemoMode) {
            val msg = if (node.isEmptyNode) {
                "这是一个演示【空节点】：原文件已删除，因下含 $childCount 个衍生子节点而自动保留，清空全部子节点后才允许彻底移除。"
            } else {
                "演示节点：${node.displayName}\n类型：${node.opType.badgeLabel}（${node.opDetail.ifEmpty { "原始录屏" }}）\n\n在真实使用中，点击任意节点可直接播放、继续压缩/剪辑/打码生成子节点、分享或删除。"
            }
            MaterialAlertDialogBuilder(this)
                .setTitle("🎓 演示画板节点预览")
                .setMessage(msg)
                .setPositiveButton("知道了", null)
                .show()
            return
        }
        val sheet = BottomSheetDialog(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(24))
        }
        val header = TextView(this).apply {
            text = if (node.isEmptyNode) "⬜ [空节点] ${node.displayName}" else node.displayName
            textSize = 15f
            paint.isFakeBoldText = true
            setPadding(0, 0, 0, dp(10))
        }
        container.addView(header)

        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (node.isEmptyNode) {
            if (childCount > 0) {
                actions.add("ℹ️ 空节点说明（下含 $childCount 个子节点，需先清空子节点）" to {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("⬜ 空节点保护机制")
                        .setMessage("该节点原文件已删除，但下方仍有 $childCount 个衍生子节点，因此保留为树中空节点。待全部子节点删除后即可彻底删除此节点。")
                        .setPositiveButton("知道了", null)
                        .show()
                })
            } else {
                actions.add("🗑️ 彻底删除此空节点" to { confirmPurgeEmptyNode(node) })
            }
        } else {
            actions.add("▶️ 播放文件" to { playNode(node) })
            if (!node.isAudio) {
                actions.add("🗜️ 压缩 / 转换格式（后台运行 · 添加子节点）" to { showCompressDialog(node) })
                actions.add("✂️ 剪辑视频（添加子节点）" to { VideoTrimDialog.show(this, lifecycleScope, node) })
                actions.add("🔲 区域打码（添加子节点）" to { startActivity(VideoMosaicEditorActivity.createIntent(this, node)) })
            }
            actions.add("🏷️ 管理节点标签" to { showTagsDialog(node) })
            actions.add("ℹ️ 查看本地路径与详细信息" to { showDetailsDialog(group, node, childCount) })
            actions.add("✏️ 重命名文件" to { promptRenameNode(node) })
            actions.add("📤 分享文件" to { shareNode(node) })
            val delLabel = if (childCount > 0) "🗑️ 删除文件（保留为树中空节点）" else "🗑️ 删除文件"
            actions.add(delLabel to { promptDeleteNode(node, childCount) })
        }

        for ((label, action) in actions) {
            val tv = TextView(this).apply {
                text = label
                textSize = 14f
                setPadding(dp(6), dp(12), dp(6), dp(12))
                setOnClickListener {
                    sheet.dismiss()
                    action()
                }
            }
            container.addView(tv)
        }
        sheet.setContentView(container)
        sheet.show()
    }

    private fun showCompressDialog(node: VideoNode) {
        val uri = node.parsedUri() ?: return
        val presets = TranscodePreset.entries
        var selectedIdx = 0
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }
        val radioGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        presets.forEachIndexed { idx, preset ->
            radioGroup.addView(
                RadioButton(this).apply {
                    id = View.generateViewId()
                    text = "${preset.title}\n${preset.subtitle}"
                    textSize = 13f
                    setPadding(dp(6), dp(8), dp(4), dp(8))
                    tag = idx
                    isChecked = idx == 0
                }
            )
        }
        radioGroup.setOnCheckedChangeListener { g, id ->
            selectedIdx = (g.findViewById<RadioButton>(id)?.tag as? Int) ?: 0
        }
        root.addView(radioGroup)
        val cbDeleteOrig = CheckBox(this).apply {
            text = "转换成功后删除原文件（原节点保留为空节点）"
            textSize = 12.5f
            isChecked = false
        }
        root.addView(cbDeleteOrig)

        MaterialAlertDialogBuilder(this)
            .setTitle("🗜️ 后台压缩 / 转换格式")
            .setView(root)
            .setPositiveButton("提交后台处理") { _, _ ->
                MediaProcessService.enqueue(
                    this,
                    MediaProcessJob(
                        parentNodeId = node.nodeId,
                        inputUri = uri,
                        sourceDisplayName = node.displayName,
                        sourceSizeBytes = node.sizeBytes,
                        deleteOriginalOnSuccess = cbDeleteOrig.isChecked,
                        kind = ProcessJobKind.Compress(presets[selectedIdx])
                    )
                )
                Toast.makeText(this, "已加入后台处理队列，完成后画板自动更新", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun playNode(node: VideoNode) {
        val uri = node.parsedUri() ?: return
        val mime = if (node.isAudio) "audio/mp4" else "video/mp4"
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (_: Throwable) {
            Toast.makeText(this, "未找到可播放此文件的播放器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareNode(node: VideoNode) {
        val uri = node.parsedUri() ?: return
        val mime = if (node.isAudio) "audio/mp4" else "video/mp4"
        try {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "分享文件"))
        } catch (_: Throwable) {
            Toast.makeText(this, "分享失败", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showTagsDialog(node: VideoNode) {
        val currentTags = VideoTreeStore.getNodeTags(this, node).toMutableSet()
        val all = (VideoMetaStore.PRESET_TAGS + currentTags).distinct()
        val checked = BooleanArray(all.size) { all[it] in currentTags }
        MaterialAlertDialogBuilder(this)
            .setTitle("🏷️ 管理节点标签")
            .setMultiChoiceItems(all.map { "#$it" }.toTypedArray(), checked) { _, which, isChecked ->
                if (isChecked) currentTags.add(all[which]) else currentTags.remove(all[which])
            }
            .setPositiveButton("保存") { _, _ ->
                VideoTreeStore.setNodeTags(this, node, currentTags)
                reloadTree(autoFit = false)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDetailsDialog(group: VideoGroup, node: VideoNode, childCount: Int) {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(node.createdAtSec * 1000L))
        val sizeMb = node.sizeBytes / (1024.0 * 1024.0)
        val localPath = node.localAbsolutePath()
        val msg = "文件名：${node.displayName}\n类型：${node.opType.badgeLabel} ${node.opDetail}\n子节点：$childCount 个 · 组内共 ${group.totalNodeCount} 节点\n大小：%.2f MB\n路径：$localPath\n创建时间：$dateStr".format(sizeMb)
        MaterialAlertDialogBuilder(this)
            .setTitle("节点详细信息")
            .setMessage(msg)
            .setPositiveButton("复制路径") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("path", localPath))
                Toast.makeText(this, "已复制路径", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun promptRenameNode(node: VideoNode) {
        val uri = node.parsedUri() ?: return
        val input = EditText(this).apply {
            setText(node.displayName.substringBeforeLast('.'))
            setSelection(text.length)
            isSingleLine = true
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("重命名节点文件")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val base = input.text.toString().trim()
                if (base.isEmpty()) return@setPositiveButton
                val ext = if (node.isAudio) ".m4a" else ".mp4"
                lifecycleScope.launch(Dispatchers.IO) {
                    val ok = GallerySaver.renameMedia(applicationContext, uri, base, node.isAudio)
                    if (ok) VideoTreeStore.updateNodeDisplayName(applicationContext, node.nodeId, "$base$ext")
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@VideoTreeCanvasActivity, if (ok) "重命名成功" else "重命名失败", Toast.LENGTH_SHORT).show()
                        reloadTree(autoFit = false)
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun promptDeleteNode(node: VideoNode, childCount: Int) {
        val msg = if (childCount > 0) {
            "确定删除「${node.displayName}」的媒体文件吗？\n\n因下方仍有 $childCount 个子节点，此节点将保留为空节点。"
        } else {
            "确定彻底删除「${node.displayName}」吗？"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (childCount > 0) "删除文件（保留空节点）" else "确认删除")
            .setMessage(msg)
            .setPositiveButton("删除") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val outcome = VideoTreeStore.deleteNodeMedia(applicationContext, node.nodeId)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@VideoTreeCanvasActivity,
                            if (outcome == DeleteNodeOutcome.CONVERTED_TO_EMPTY_NODE) "已删除原文件，保留为空节点" else "已彻底删除",
                            Toast.LENGTH_SHORT
                        ).show()
                        reloadTree(autoFit = false)
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmPurgeEmptyNode(node: VideoNode) {
        MaterialAlertDialogBuilder(this)
            .setTitle("彻底删除空节点")
            .setMessage("空节点「${node.displayName}」下已无子节点，确定彻底移除吗？")
            .setPositiveButton("彻底删除") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val outcome = VideoTreeStore.purgeEmptyNodeIfLeaf(applicationContext, node.nodeId)
                    withContext(Dispatchers.Main) {
                        if (outcome == DeleteNodeOutcome.REMOVED_COMPLETELY) {
                            Toast.makeText(this@VideoTreeCanvasActivity, "已彻底删除空节点", Toast.LENGTH_SHORT).show()
                            reloadTree(autoFit = false)
                        } else {
                            Toast.makeText(this@VideoTreeCanvasActivity, "该空节点仍有子节点，无法删除", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun buildDemoVideoGroup(): VideoGroup {
        val now = System.currentTimeMillis() / 1000L
        val nRoot = VideoNode("demo_root", null, 1L, "content://demo/1", false, "微信重要沟通_原片.mp4", NodeOpType.ORIGINAL, "720P 原片", now - 600, 480L * 1024 * 1024, 900_000L)
        val nEmpty = VideoNode("demo_comp", "demo_root", null, null, false, "微信重要沟通_H265.mp4", NodeOpType.COMPRESS, "H.265 720P", now - 500, 0L, 900_000L)
        val nTrim = VideoNode("demo_trim", "demo_comp", 3L, "content://demo/3", false, "重点片段_02分-08分.mp4", NodeOpType.TRIM, "02:00-08:00 · 无损", now - 400, 52L * 1024 * 1024, 360_000L)
        val nMosaic = VideoNode("demo_mosaic", "demo_trim", 4L, "content://demo/4", false, "对外脱敏版_打码.mp4", NodeOpType.MOSAIC, "2 处马赛克", now - 300, 46L * 1024 * 1024, 360_000L)
        val nAudio = VideoNode("demo_audio", "demo_root", 5L, "content://demo/5", true, "纯语音归档.m4a", NodeOpType.AUDIO, "M4A / AAC", now - 200, 7L * 1024 * 1024, 900_000L)
        val all = listOf(nRoot, nEmpty, nTrim, nMosaic, nAudio)
        val entries = listOf(
            com.callrecorder.screen.recorder.TreeRowEntry(nRoot, 0, "", 2),
            com.callrecorder.screen.recorder.TreeRowEntry(nEmpty, 1, "├─ ", 1),
            com.callrecorder.screen.recorder.TreeRowEntry(nTrim, 2, "│   └─ ", 1),
            com.callrecorder.screen.recorder.TreeRowEntry(nMosaic, 3, "│       └─ ", 0),
            com.callrecorder.screen.recorder.TreeRowEntry(nAudio, 1, "└─ ", 0)
        )
        return VideoGroup(
            rootNode = nRoot,
            treeEntries = entries,
            flatNodes = all,
            maxDepth = 3,
            totalLiveSizeBytes = all.sumOf { it.sizeBytes },
            liveFileCount = 4,
            totalNodeCount = 5,
            groupTags = listOf("重要", "演示"),
            isPinned = false,
            sortTimestampSec = now,
            maxDurationMs = 900_000L,
            thumbVideoNode = null
        )
    }

    /**
     * Custom 2D Pan + Pinch-to-Zoom Interactive Tree Canvas with Tidy Subtree Layout
     * and smooth cubic Bézier curves.
     */
    private class InteractiveTreeCanvasView(
        context: Context,
        private val onZoomChanged: (Float) -> Unit,
        private val onNodeClicked: (VideoNode, Int) -> Unit
    ) : View(context) {

        private data class LayoutNode(
            val node: VideoNode,
            val childCount: Int,
            val children: List<LayoutNode>,
            var x: Float = 0f,
            var y: Float = 0f,
            var subtreeSpan: Float = 0f,
            val rect: RectF = RectF()
        )

        var horizontalLayout: Boolean = false

        private val d = context.resources.displayMetrics.density
        private val nodeW = 196f * d
        private val nodeH = 74f * d
        private val gapSibling = 26f * d
        private val gapLevel = 54f * d
        private val minScale = 0.22f
        private val maxScale = 2.6f

        private var group: VideoGroup? = null
        private var layoutRoot: LayoutNode? = null
        private val allLayoutNodes = mutableListOf<LayoutNode>()
        private val treeBounds = RectF()

        private var scaleFactor = 1.0f
        private var translateX = 0f
        private var translateY = 0f
        private var pendingAutoFit = false

        // Paints
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(38, 148, 163, 184)
            strokeWidth = 2f
        }
        private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#64748B")
            strokeWidth = 2.4f * d
            strokeCap = Paint.Cap.ROUND
        }
        private val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#1E293B")
        }
        private val emptyCardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#172033")
        }
        private val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#334155")
            strokeWidth = 1.5f * d
        }
        private val emptyStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#94A3B8")
            strokeWidth = 1.6f * d
            pathEffect = DashPathEffect(floatArrayOf(8f * d, 6f * d), 0f)
        }
        private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 11f * d
            isFakeBoldText = true
        }
        private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F8FAFC")
            textSize = 12.5f * d
            isFakeBoldText = true
        }
        private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = 10.5f * d
        }
        private val edgePath = Path()

        private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val prevScale = scaleFactor
                val nextScale = (scaleFactor * detector.scaleFactor).coerceIn(minScale, maxScale)
                val ratio = nextScale / prevScale
                val fx = detector.focusX
                val fy = detector.focusY
                translateX = fx - (fx - translateX) * ratio
                translateY = fy - (fy - translateY) * ratio
                scaleFactor = nextScale
                onZoomChanged(scaleFactor)
                invalidate()
                return true
            }
        })

        private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (!scaleDetector.isInProgress) {
                    translateX -= distanceX
                    translateY -= distanceY
                    invalidate()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                fitTreeToScreen()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val worldX = (e.x - translateX) / scaleFactor
                val worldY = (e.y - translateY) / scaleFactor
                val hit = allLayoutNodes.firstOrNull { it.rect.contains(worldX, worldY) }
                if (hit != null) {
                    onNodeClicked(hit.node, hit.childCount)
                    return true
                }
                return false
            }
        })

        fun setGroup(g: VideoGroup, autoFit: Boolean) {
            group = g
            buildTreeLayout()
            if (autoFit) {
                if (width > 0 && height > 0) fitTreeToScreen() else pendingAutoFit = true
            } else {
                invalidate()
            }
        }

        fun rebuildLayoutAndFit() {
            buildTreeLayout()
            fitTreeToScreen()
        }

        fun zoomBy(factor: Float) {
            if (width <= 0 || height <= 0) return
            val cx = width / 2f
            val cy = height / 2f
            val prev = scaleFactor
            val next = (scaleFactor * factor).coerceIn(minScale, maxScale)
            val ratio = next / prev
            translateX = cx - (cx - translateX) * ratio
            translateY = cy - (cy - translateY) * ratio
            scaleFactor = next
            onZoomChanged(scaleFactor)
            invalidate()
        }

        fun fitTreeToScreen() {
            if (width <= 0 || height <= 0 || treeBounds.isEmpty) return
            val padX = 28f * d
            val padY = 42f * d
            val availW = (width - padX * 2f).coerceAtLeast(100f)
            val availH = (height - padY * 2f - 40f * d).coerceAtLeast(100f)
            val fitScale = min(availW / treeBounds.width(), availH / treeBounds.height())
                .coerceIn(minScale, 1.15f)
            scaleFactor = fitScale
            translateX = width / 2f - treeBounds.centerX() * scaleFactor
            translateY = (height - 28f * d) / 2f - treeBounds.centerY() * scaleFactor
            onZoomChanged(scaleFactor)
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (pendingAutoFit && w > 0 && h > 0) {
                pendingAutoFit = false
                fitTreeToScreen()
            }
        }

        private fun buildTreeLayout() {
            allLayoutNodes.clear()
            treeBounds.setEmpty()
            val g = group ?: return

            val childrenMap = HashMap<String, MutableList<VideoNode>>()
            for (n in g.flatNodes) {
                if (n.parentId != null) {
                    childrenMap.getOrPut(n.parentId) { mutableListOf() }.add(n)
                }
            }
            childrenMap.values.forEach { it.sortBy { c -> c.createdAtSec } }

            fun makeNode(n: VideoNode): LayoutNode {
                val kids = childrenMap[n.nodeId].orEmpty().map { makeNode(it) }
                return LayoutNode(node = n, childCount = kids.size, children = kids)
            }

            val rootLn = makeNode(g.rootNode)
            layoutRoot = rootLn

            if (!horizontalLayout) {
                // Top-down vertical tree
                fun measureSpan(ln: LayoutNode): Float {
                    if (ln.children.isEmpty()) {
                        ln.subtreeSpan = nodeW
                    } else {
                        val sum = ln.children.sumOf { measureSpan(it).toDouble() }.toFloat() +
                            gapSibling * (ln.children.size - 1)
                        ln.subtreeSpan = max(nodeW, sum)
                    }
                    return ln.subtreeSpan
                }
                fun assignPos(ln: LayoutNode, leftX: Float, depth: Int) {
                    ln.x = leftX + ln.subtreeSpan / 2f
                    ln.y = depth * (nodeH + gapLevel) + nodeH / 2f
                    ln.rect.set(ln.x - nodeW / 2f, ln.y - nodeH / 2f, ln.x + nodeW / 2f, ln.y + nodeH / 2f)
                    allLayoutNodes.add(ln)
                    var curX = leftX
                    val childrenTotal = ln.children.sumOf { it.subtreeSpan.toDouble() }.toFloat() +
                        gapSibling * max(0, ln.children.size - 1)
                    if (childrenTotal < ln.subtreeSpan) {
                        curX += (ln.subtreeSpan - childrenTotal) / 2f
                    }
                    for (child in ln.children) {
                        assignPos(child, curX, depth + 1)
                        curX += child.subtreeSpan + gapSibling
                    }
                }
                measureSpan(rootLn)
                assignPos(rootLn, 0f, 0)
            } else {
                // Left-to-right horizontal tree
                fun measureSpan(ln: LayoutNode): Float {
                    if (ln.children.isEmpty()) {
                        ln.subtreeSpan = nodeH
                    } else {
                        val sum = ln.children.sumOf { measureSpan(it).toDouble() }.toFloat() +
                            gapSibling * (ln.children.size - 1)
                        ln.subtreeSpan = max(nodeH, sum)
                    }
                    return ln.subtreeSpan
                }
                fun assignPos(ln: LayoutNode, topY: Float, depth: Int) {
                    ln.x = depth * (nodeW + gapLevel) + nodeW / 2f
                    ln.y = topY + ln.subtreeSpan / 2f
                    ln.rect.set(ln.x - nodeW / 2f, ln.y - nodeH / 2f, ln.x + nodeW / 2f, ln.y + nodeH / 2f)
                    allLayoutNodes.add(ln)
                    var curY = topY
                    val childrenTotal = ln.children.sumOf { it.subtreeSpan.toDouble() }.toFloat() +
                        gapSibling * max(0, ln.children.size - 1)
                    if (childrenTotal < ln.subtreeSpan) {
                        curY += (ln.subtreeSpan - childrenTotal) / 2f
                    }
                    for (child in ln.children) {
                        assignPos(child, curY, depth + 1)
                        curY += child.subtreeSpan + gapSibling
                    }
                }
                measureSpan(rootLn)
                assignPos(rootLn, 0f, 0)
            }

            if (allLayoutNodes.isNotEmpty()) {
                var minX = Float.MAX_VALUE
                var minY = Float.MAX_VALUE
                var maxX = -Float.MAX_VALUE
                var maxY = -Float.MAX_VALUE
                for (ln in allLayoutNodes) {
                    minX = min(minX, ln.rect.left)
                    minY = min(minY, ln.rect.top)
                    maxX = max(maxX, ln.rect.right)
                    maxY = max(maxY, ln.rect.bottom)
                }
                treeBounds.set(minX, minY, maxX, maxY)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val s = scaleDetector.onTouchEvent(event)
            val g = gestureDetector.onTouchEvent(event)
            return s || g || super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            drawSubtleDotGrid(canvas)

            canvas.save()
            canvas.translate(translateX, translateY)
            canvas.scale(scaleFactor, scaleFactor)

            // 1. Draw smooth Bézier edges
            layoutRoot?.let { drawEdges(canvas, it) }

            // 2. Draw all node cards
            for (ln in allLayoutNodes) {
                drawNodeCard(canvas, ln)
            }

            canvas.restore()
        }

        private fun drawSubtleDotGrid(canvas: Canvas) {
            val step = (28f * d * scaleFactor).coerceIn(18f * d, 64f * d)
            val offsetX = ((translateX % step) + step) % step
            val offsetY = ((translateY % step) + step) % step
            var y = offsetY
            while (y < height) {
                var x = offsetX
                while (x < width) {
                    canvas.drawPoint(x, y, gridPaint)
                    x += step
                }
                y += step
            }
        }

        private fun drawEdges(canvas: Canvas, parent: LayoutNode) {
            for (child in parent.children) {
                edgePath.reset()
                if (!horizontalLayout) {
                    val sx = parent.rect.centerX()
                    val sy = parent.rect.bottom
                    val ex = child.rect.centerX()
                    val ey = child.rect.top
                    val midY = (sy + ey) / 2f
                    edgePath.moveTo(sx, sy)
                    edgePath.cubicTo(sx, midY, ex, midY, ex, ey)
                } else {
                    val sx = parent.rect.right
                    val sy = parent.rect.centerY()
                    val ex = child.rect.left
                    val ey = child.rect.centerY()
                    val midX = (sx + ex) / 2f
                    edgePath.moveTo(sx, sy)
                    edgePath.cubicTo(midX, sy, midX, ey, ex, ey)
                }
                canvas.drawPath(edgePath, edgePaint)
                drawEdges(canvas, child)
            }
        }

        private fun drawNodeCard(canvas: Canvas, ln: LayoutNode) {
            val n = ln.node
            val r = ln.rect
            val radius = 12f * d

            // Background + border
            canvas.drawRoundRect(r, radius, radius, if (n.isEmptyNode) emptyCardBgPaint else cardBgPaint)
            canvas.drawRoundRect(r, radius, radius, if (n.isEmptyNode) emptyStrokePaint else cardStrokePaint)

            // Left color accent bar
            val accentColor = if (n.isEmptyNode) {
                Color.parseColor("#64748B")
            } else {
                when (n.opType) {
                    NodeOpType.ORIGINAL -> Color.parseColor("#6366F1")
                    NodeOpType.COMPRESS -> Color.parseColor("#10B981")
                    NodeOpType.TRIM -> Color.parseColor("#F59E0B")
                    NodeOpType.MOSAIC -> Color.parseColor("#F43F5E")
                    NodeOpType.AUDIO -> Color.parseColor("#06B6D4")
                }
            }
            accentPaint.color = accentColor
            canvas.drawRoundRect(
                RectF(r.left + 3f * d, r.top + 8f * d, r.left + 8f * d, r.bottom - 8f * d),
                3f * d, 3f * d, accentPaint
            )

            val padLeft = r.left + 15f * d
            val maxTextW = (r.width() - 24f * d).coerceAtLeast(40f)

            // Line 1: op badge + child count
            val emoji = if (n.isEmptyNode) "⬜" else when (n.opType) {
                NodeOpType.ORIGINAL -> "🎬"
                NodeOpType.COMPRESS -> "🗜️"
                NodeOpType.TRIM -> "✂️"
                NodeOpType.MOSAIC -> "🔲"
                NodeOpType.AUDIO -> "🔊"
            }
            val badgeLabel = if (n.isEmptyNode) {
                if (ln.childCount > 0) "$emoji 空节点 · 下含 ${ln.childCount} 节点" else "$emoji 空节点 · 可彻底删除"
            } else {
                val kidHint = if (ln.childCount > 0) " · ${ln.childCount} 子节点" else ""
                "$emoji ${n.opType.badgeLabel}$kidHint"
            }
            badgePaint.color = accentColor
            canvas.drawText(
                TextUtils.ellipsize(badgeLabel, badgePaint, maxTextW, TextUtils.TruncateAt.END).toString(),
                padLeft, r.top + 20f * d, badgePaint
            )

            // Line 2: display name
            titlePaint.alpha = if (n.isEmptyNode) 150 else 255
            canvas.drawText(
                TextUtils.ellipsize(n.displayName, titlePaint, maxTextW, TextUtils.TruncateAt.MIDDLE).toString(),
                padLeft, r.top + 41f * d, titlePaint
            )

            // Line 3: size + duration / empty status
            val subText = if (n.isEmptyNode) {
                if (ln.childCount > 0) "原文件已删 · 点击查看" else "原文件已删 · 点击彻底移除"
            } else {
                val mb = n.sizeBytes / (1024.0 * 1024.0)
                val dur = (n.durationMs / 1000L).coerceAtLeast(0L)
                val durStr = if (dur > 0L) " · ${String.format("%02d:%02d", dur / 60, dur % 60)}" else ""
                val detail = n.opDetail.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""
                "%.2f MB$durStr$detail".format(mb)
            }
            canvas.drawText(
                TextUtils.ellipsize(subText, subPaint, maxTextW, TextUtils.TruncateAt.END).toString(),
                padLeft, r.top + 60f * d, subPaint
            )
        }
    }
}
