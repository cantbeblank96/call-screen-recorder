package com.callrecorder.screen.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.callrecorder.screen.i18n.tr
import com.callrecorder.screen.mux.MediaProcessJob
import com.callrecorder.screen.mux.MediaProcessService
import com.callrecorder.screen.mux.MosaicRegion
import com.callrecorder.screen.mux.MosaicSpec
import com.callrecorder.screen.mux.ProcessJobKind
import com.callrecorder.screen.mux.VideoTranscoder
import com.callrecorder.screen.recorder.VideoNode
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.slider.RangeSlider
import com.google.android.material.slider.Slider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen interactive visual region mosaic / privacy redaction editor.
 * Users scrub to any frame, drag directly on the video preview to draw up to 12 mosaic boxes,
 * choose pixelate vs solid mask + time range, and dispatch GPU hardware encoding to [MediaProcessService].
 */
class VideoMosaicEditorActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_NODE_ID = "extra_node_id"
        private const val EXTRA_URI = "extra_uri"
        private const val EXTRA_DISPLAY_NAME = "extra_display_name"
        private const val EXTRA_SIZE_BYTES = "extra_size_bytes"
        private const val EXTRA_DURATION_MS = "extra_duration_ms"

        fun createIntent(context: Context, node: VideoNode): Intent {
            return Intent(context, VideoMosaicEditorActivity::class.java).apply {
                putExtra(EXTRA_NODE_ID, node.nodeId)
                putExtra(EXTRA_URI, node.mediaUri ?: "")
                putExtra(EXTRA_DISPLAY_NAME, node.displayName)
                putExtra(EXTRA_SIZE_BYTES, node.sizeBytes)
                putExtra(EXTRA_DURATION_MS, node.durationMs)
            }
        }
    }

    private lateinit var videoUri: Uri
    private var parentNodeId: String = ""
    private var displayName: String = ""
    private var sizeBytes: Long = 0L
    private var totalDurationMs: Long = 10_000L

    private lateinit var ivPreview: ImageView
    private lateinit var overlayView: MosaicOverlayView
    private lateinit var tvRegionCount: TextView
    private lateinit var tvPreviewTime: TextView
    private lateinit var sliderScrub: Slider
    private lateinit var cbFullDuration: CheckBox
    private lateinit var rangeTimeBox: LinearLayout
    private lateinit var tvMosaicRange: TextView
    private lateinit var rangeSliderMosaic: RangeSlider
    private lateinit var sliderDensity: Slider
    private lateinit var cbCompactOutput: CheckBox
    private lateinit var cbDeleteOriginal: CheckBox

    private var solidBlockMode: Boolean = false
    private var frameJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        parentNodeId = intent.getStringExtra(EXTRA_NODE_ID).orEmpty()
        val uriStr = intent.getStringExtra(EXTRA_URI).orEmpty()
        displayName = intent.getStringExtra(EXTRA_DISPLAY_NAME).orEmpty()
        sizeBytes = intent.getLongExtra(EXTRA_SIZE_BYTES, 0L)
        totalDurationMs = intent.getLongExtra(EXTRA_DURATION_MS, 10_000L).coerceAtLeast(1000L)

        if (uriStr.isBlank()) {
            Toast.makeText(this, tr("无效的视频路径", "Invalid video path", "無效的影片路徑"), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        videoUri = Uri.parse(uriStr)

        setContentView(buildEditorLayout())
        loadMetadataAndFirstFrame()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildEditorLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111318"))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        // Compact single-line Top App Bar (Android 15 Edge-to-Edge safe via SystemBarInsets)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(6))
            setBackgroundColor(Color.parseColor("#1A1D24"))
        }
        SystemBarInsets.apply(topBar)
        val btnBack = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = tr("返回", "Back", "返回")
            textSize = 12f
            setTextColor(Color.WHITE)
            minWidth = 0
            minHeight = 0
            insetTop = 0
            insetBottom = 0
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32))
            setOnClickListener { finish() }
        }
        val tvTitle = TextView(this).apply {
            text = tr("🔲 区域打码", "🔲 Blur Region", "🔲 區域打碼")
            setTextColor(Color.WHITE)
            textSize = 15.5f
            paint.isFakeBoldText = true
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        }
        val btnUndo = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = tr("撤销", "Undo", "復原")
            textSize = 12f
            setTextColor(Color.WHITE)
            minWidth = 0
            minHeight = 0
            insetTop = 0
            insetBottom = 0
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32))
            setOnClickListener { overlayView.undoLast() }
        }
        val btnClear = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = tr("清空", "Clear", "清空")
            textSize = 12f
            setTextColor(Color.parseColor("#FCA5A5"))
            minWidth = 0
            minHeight = 0
            insetTop = 0
            insetBottom = 0
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply {
                marginStart = dp(6)
            }
            setOnClickListener { overlayView.clearAll() }
        }
        topBar.addView(btnBack)
        topBar.addView(tvTitle)
        topBar.addView(btnUndo)
        topBar.addView(btnClear)
        root.addView(topBar)

        tvRegionCount = TextView(this).apply {
            text = tr("在画面上拖框添加打码区", "Drag on video to add blur regions", "在畫面上拖曳框選打碼區域")
            setTextColor(Color.parseColor("#CBD5E1"))
            setBackgroundColor(Color.parseColor("#1A1D24"))
            textSize = 11.5f
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), dp(2), dp(12), dp(8))
        }
        root.addView(tvRegionCount)

        // Center Video Preview + Interactive Touch Mosaic Overlay
        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.BLACK)
        }
        ivPreview = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        overlayView = MosaicOverlayView(this) { count ->
            tvRegionCount.text = if (count == 0) {
                tr("在画面上拖框添加打码区", "Drag on video to add blur regions", "在畫面上拖曳框選打碼區域")
            } else {
                tr("已选 $count 处 · 点方框可移除", "$count region(s) · Tap box to remove", "已選 $count 處 · 點擊方框可移除")
            }
        }.apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        stage.addView(ivPreview)
        stage.addView(overlayView)
        root.addView(stage)

        // Bottom Controls Panel (scrollable on compact screens)
        val panelScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setBackgroundColor(Color.parseColor("#1A1D24"))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(18))
        }

        // Frame scrubber
        tvPreviewTime = TextView(this).apply {
            text = tr("预览：00:00", "Preview: 00:00", "預覽：00:00")
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
        }
        sliderScrub = Slider(this).apply {
            valueFrom = 0f
            valueTo = 10f
            value = 0f
            isEnabled = false
        }
        panel.addView(tvPreviewTime)
        panel.addView(sliderScrub)

        // Style toggle (Pixelate vs Solid privacy mask)
        val styleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val tvStyle = TextView(this).apply {
            text = tr("样式：", "Style:", "樣式：")
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
        }
        val toggleStyle = MaterialButtonToggleGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            }
        }
        val btnPixel = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            id = View.generateViewId()
            text = tr("马赛克", "Mosaic", "馬賽克")
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
            insetTop = 0
            insetBottom = 0
        }
        val btnSolid = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            id = View.generateViewId()
            text = tr("纯黑遮挡", "Solid Mask", "純黑遮擋")
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
            insetTop = 0
            insetBottom = 0
        }
        fun refreshStyleButtonColors() {
            btnPixel.setTextColor(if (!solidBlockMode) Color.parseColor("#111827") else Color.parseColor("#E2E8F0"))
            btnSolid.setTextColor(if (solidBlockMode) Color.parseColor("#111827") else Color.parseColor("#E2E8F0"))
        }
        toggleStyle.addView(btnPixel)
        toggleStyle.addView(btnSolid)
        toggleStyle.check(btnPixel.id)
        refreshStyleButtonColors()
        toggleStyle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                solidBlockMode = (checkedId == btnSolid.id)
                refreshStyleButtonColors()
                overlayView.solidMode = solidBlockMode
                overlayView.invalidate()
            }
        }
        styleRow.addView(tvStyle)
        styleRow.addView(toggleStyle)
        panel.addView(styleRow)

        // Mosaic block coarseness slider
        val densityRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvDensity = TextView(this).apply {
            text = tr("细腻度：", "Grid Size:", "細膩度：")
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
        }
        sliderDensity = Slider(this).apply {
            valueFrom = 16f
            valueTo = 56f
            stepSize = 4f
            value = 32f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        densityRow.addView(tvDensity)
        densityRow.addView(sliderDensity)
        panel.addView(densityRow)

        // Time range toggle
        cbFullDuration = CheckBox(this).apply {
            text = tr("全程生效", "Apply to entire video", "全程生效")
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12.5f
            isChecked = true
        }
        rangeTimeBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        tvMosaicRange = TextView(this).apply {
            text = tr("打码生效区间：00:00 → 00:10", "Active range: 00:00 → 00:10", "打碼生效區間：00:00 → 00:10")
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 12f
        }
        rangeSliderMosaic = RangeSlider(this).apply {
            valueFrom = 0f
            valueTo = 10f
            values = listOf(0f, 10f)
        }
        rangeTimeBox.addView(tvMosaicRange)
        rangeTimeBox.addView(rangeSliderMosaic)
        cbFullDuration.setOnCheckedChangeListener { _, checked ->
            rangeTimeBox.visibility = if (checked) View.GONE else View.VISIBLE
        }
        panel.addView(cbFullDuration)
        panel.addView(rangeTimeBox)

        // Compact + delete original checkboxes
        cbCompactOutput = CheckBox(this).apply {
            text = tr("同时压缩为 720P", "Also compress to 720P", "同時壓縮為 720P")
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12.5f
            isChecked = false
        }
        cbDeleteOriginal = CheckBox(this).apply {
            text = tr("完成后删除原视频", "Delete original after processing", "完成後刪除原影片")
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12.5f
            isChecked = false
        }
        panel.addView(cbCompactOutput)
        panel.addView(cbDeleteOriginal)

        // Submit button
        val btnApply = MaterialButton(this).apply {
            text = tr("开始打码", "Apply Blur", "開始打碼")
            textSize = 14.5f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                topMargin = dp(8)
            }
            setOnClickListener { submitMosaicJob() }
        }
        panel.addView(btnApply)

        panelScroll.addView(panel)
        SystemBarInsets.apply(null, panel)
        root.addView(panelScroll)
        return root
    }

    private var sharedRetriever: MediaMetadataRetriever? = null
    private val retrieverLock = Any()

    override fun onDestroy() {
        frameJob?.cancel()
        synchronized(retrieverLock) {
            runCatching { sharedRetriever?.release() }
            sharedRetriever = null
        }
        super.onDestroy()
    }

    private fun getOrCreateRetriever(): MediaMetadataRetriever? {
        return synchronized(retrieverLock) {
            sharedRetriever ?: runCatching {
                MediaMetadataRetriever().apply { setDataSource(applicationContext, videoUri) }
            }.getOrNull()?.also { sharedRetriever = it }
        }
    }

    private fun extractScaledFrame(mmr: MediaMetadataRetriever, timeUs: Long): Bitmap? {
        return runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                mmr.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 1280)
            } else {
                mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        }.getOrNull()
    }

    private fun loadMetadataAndFirstFrame() {
        lifecycleScope.launch(Dispatchers.IO) {
            val res = try {
                val mmr = getOrCreateRetriever()
                if (mmr != null) {
                    val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    val bmp = extractScaledFrame(mmr, 0L)
                    dur to bmp
                } else {
                    0L to null
                }
            } catch (_: Throwable) {
                0L to null
            }
            withContext(Dispatchers.Main) {
                totalDurationMs = maxOf(res.first, totalDurationMs, 2000L)
                val maxSec = (totalDurationMs / 1000f).coerceAtLeast(2f)
                sliderScrub.valueFrom = 0f
                sliderScrub.valueTo = maxSec
                sliderScrub.value = 0f
                sliderScrub.isEnabled = true

                rangeSliderMosaic.valueFrom = 0f
                rangeSliderMosaic.valueTo = maxSec
                rangeSliderMosaic.values = listOf(0f, maxSec)
                tvMosaicRange.text = tr(
                    "打码生效区间：00:00 → ${fmtMs(totalDurationMs)}",
                    "Active range: 00:00 → ${fmtMs(totalDurationMs)}",
                    "打碼生效區間：00:00 → ${fmtMs(totalDurationMs)}"
                )

                if (res.second != null) {
                    applyPreviewBitmap(res.second!!)
                }

                sliderScrub.addOnChangeListener { _, value, fromUser ->
                    val ms = (value * 1000L).toLong()
                    tvPreviewTime.text = tr("预览：${fmtMs(ms)}", "Preview: ${fmtMs(ms)}", "預覽：${fmtMs(ms)}")
                    if (fromUser) loadPreviewFrame(ms)
                }
                rangeSliderMosaic.addOnChangeListener { slider, _, _ ->
                    val v = slider.values
                    if (v.size >= 2) {
                        val s = fmtMs((v[0] * 1000L).toLong())
                        val e = fmtMs((v[1] * 1000L).toLong())
                        tvMosaicRange.text = tr("打码生效区间：$s → $e", "Active range: $s → $e", "打碼生效區間：$s → $e")
                    }
                }
            }
        }
    }

    private fun loadPreviewFrame(timeMs: Long) {
        frameJob?.cancel()
        frameJob = lifecycleScope.launch(Dispatchers.IO) {
            // 90ms debounce avoids decoding dozens of bitmaps during fast finger scrubbing
            kotlinx.coroutines.delay(90L)
            val bmp = try {
                val mmr = getOrCreateRetriever()
                if (mmr != null) extractScaledFrame(mmr, timeMs * 1000L) else null
            } catch (_: Throwable) {
                null
            }
            if (bmp != null) {
                withContext(Dispatchers.Main) {
                    applyPreviewBitmap(bmp)
                }
            }
        }
    }

    private fun applyPreviewBitmap(bmp: Bitmap) {
        ivPreview.setImageBitmap(bmp)
        ivPreview.post {
            overlayView.updateVideoContentBounds(bmp.width, bmp.height)
        }
    }

    private fun submitMosaicJob() {
        val regions = overlayView.getNormalizedRegions()
        if (regions.isEmpty()) {
            Toast.makeText(
                this,
                tr("请先在上方视频画面上拖框选择至少一个打码区域", "Drag on the preview to select at least one blur region", "請先在上方影片畫面上拖曳框選至少一個打碼區域"),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val startMs: Long
        val endMs: Long
        if (cbFullDuration.isChecked) {
            startMs = 0L
            endMs = -1L
        } else {
            val vals = rangeSliderMosaic.values
            startMs = (vals[0] * 1000L).toLong()
            endMs = (vals[1] * 1000L).toLong()
        }

        MediaProcessService.enqueue(
            this,
            MediaProcessJob(
                parentNodeId = parentNodeId,
                inputUri = videoUri,
                sourceDisplayName = displayName,
                sourceSizeBytes = sizeBytes,
                deleteOriginalOnSuccess = cbDeleteOriginal.isChecked,
                kind = ProcessJobKind.Mosaic(
                    MosaicSpec(
                        regions = regions,
                        solidBlockMode = solidBlockMode,
                        blockDensity = sliderDensity.value.toInt(),
                        startMs = startMs,
                        endMs = endMs,
                        compactOutput = cbCompactOutput.isChecked
                    )
                )
            )
        )
        Toast.makeText(this, tr("已开始后台打码", "Blurring in background", "已開始背景打碼"), Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun fmtMs(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return String.format("%02d:%02d", s / 60, s % 60)
    }

    /**
     * Interactive touch overlay accurately mapped to the FIT_CENTER video content rectangle.
     */
    private class MosaicOverlayView(
        context: Context,
        private val onCountChanged: (Int) -> Unit
    ) : View(context) {

        var solidMode: Boolean = false

        private var videoW: Int = 0
        private var videoH: Int = 0
        private val contentRect = RectF()
        private val regions = mutableListOf<MosaicRegion>()

        private var dragStartX = 0f
        private var dragStartY = 0f
        private var activeRect: RectF? = null

        private val frameBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(90, 255, 255, 255)
            strokeWidth = 2f
        }
        private val boxFillMosaicLight = Paint().apply { color = Color.argb(175, 210, 220, 232) }
        private val boxFillMosaicDark = Paint().apply { color = Color.argb(175, 110, 124, 142) }
        private val boxFillSolid = Paint().apply { color = Color.argb(235, 20, 23, 28) }
        private val boxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#10B981")
            strokeWidth = 4f
        }
        private val activeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#F59E0B")
            strokeWidth = 4.5f
            pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CC10B981")
        }
        private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 26f
            isFakeBoldText = true
        }

        fun updateVideoContentBounds(bw: Int, bh: Int) {
            videoW = bw
            videoH = bh
            recomputeContentRect()
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            recomputeContentRect()
        }

        private fun recomputeContentRect() {
            if (width <= 0 || height <= 0 || videoW <= 0 || videoH <= 0) {
                contentRect.set(0f, 0f, width.toFloat(), height.toFloat())
                return
            }
            val viewAspect = width.toFloat() / height.toFloat()
            val vidAspect = videoW.toFloat() / videoH.toFloat()
            if (vidAspect > viewAspect) {
                val h = width / vidAspect
                val top = (height - h) / 2f
                contentRect.set(0f, top, width.toFloat(), top + h)
            } else {
                val w = height * vidAspect
                val left = (width - w) / 2f
                contentRect.set(left, 0f, left + w, height.toFloat())
            }
        }

        fun getNormalizedRegions(): List<MosaicRegion> = regions.toList()

        fun undoLast() {
            if (regions.isNotEmpty()) {
                regions.removeAt(regions.lastIndex)
                onCountChanged(regions.size)
                invalidate()
            }
        }

        fun clearAll() {
            regions.clear()
            onCountChanged(0)
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (contentRect.width() <= 10f || contentRect.height() <= 10f) return false
            val cx = event.x.coerceIn(contentRect.left, contentRect.right)
            val cy = event.y.coerceIn(contentRect.top, contentRect.bottom)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = cx
                    dragStartY = cy
                    activeRect = RectF(cx, cy, cx, cy)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    activeRect?.set(min(dragStartX, cx), min(dragStartY, cy), max(dragStartX, cx), max(dragStartY, cy))
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val r = activeRect
                    activeRect = null
                    if (r != null) {
                        val moved = abs(r.width()) > 22f && abs(r.height()) > 22f
                        if (moved) {
                            if (regions.size >= VideoTranscoder.MAX_MOSAIC_REGIONS) {
                                Toast.makeText(
                                    context,
                                    context.tr(
                                        "最多支持添加 ${VideoTranscoder.MAX_MOSAIC_REGIONS} 处打码区域",
                                        "Up to ${VideoTranscoder.MAX_MOSAIC_REGIONS} regions allowed",
                                        "最多支援新增 ${VideoTranscoder.MAX_MOSAIC_REGIONS} 處打碼區域"
                                    ),
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                val norm = MosaicRegion(
                                    left = ((r.left - contentRect.left) / contentRect.width()).coerceIn(0f, 1f),
                                    top = ((r.top - contentRect.top) / contentRect.height()).coerceIn(0f, 1f),
                                    right = ((r.right - contentRect.left) / contentRect.width()).coerceIn(0f, 1f),
                                    bottom = ((r.bottom - contentRect.top) / contentRect.height()).coerceIn(0f, 1f)
                                )
                                regions.add(norm)
                                onCountChanged(regions.size)
                            }
                        } else {
                            // Short tap inside an existing box removes that box!
                            val nx = (cx - contentRect.left) / contentRect.width()
                            val ny = (cy - contentRect.top) / contentRect.height()
                            val hitIdx = regions.indexOfLast { nx in it.left..it.right && ny in it.top..it.bottom }
                            if (hitIdx >= 0) {
                                regions.removeAt(hitIdx)
                                onCountChanged(regions.size)
                                Toast.makeText(context, context.tr("已移除选中的打码区域", "Region removed", "已移除選取的打碼區域"), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (contentRect.width() <= 10f) return
            canvas.drawRect(contentRect, frameBorderPaint)

            regions.forEachIndexed { idx, reg ->
                val rect = RectF(
                    contentRect.left + reg.left * contentRect.width(),
                    contentRect.top + reg.top * contentRect.height(),
                    contentRect.left + reg.right * contentRect.width(),
                    contentRect.top + reg.bottom * contentRect.height()
                )
                drawPreviewMask(canvas, rect)
                canvas.drawRect(rect, boxStrokePaint)
                val label = "#${idx + 1} ×"
                val tw = badgeTextPaint.measureText(label)
                canvas.drawRoundRect(
                    RectF(rect.left, rect.top, rect.left + tw + 18f, rect.top + 36f),
                    6f, 6f, badgeBgPaint
                )
                canvas.drawText(label, rect.left + 9f, rect.top + 27f, badgeTextPaint)
            }

            activeRect?.let { r ->
                drawPreviewMask(canvas, r)
                canvas.drawRect(r, activeStrokePaint)
            }
        }

        private fun drawPreviewMask(canvas: Canvas, rect: RectF) {
            if (solidMode) {
                canvas.drawRect(rect, boxFillSolid)
                return
            }
            val cell = 18f
            canvas.save()
            canvas.clipRect(rect)
            var y = rect.top
            var row = 0
            while (y < rect.bottom) {
                var x = rect.left
                var col = row % 2
                while (x < rect.right) {
                    canvas.drawRect(x, y, x + cell, y + cell, if (col % 2 == 0) boxFillMosaicLight else boxFillMosaicDark)
                    x += cell
                    col++
                }
                y += cell
                row++
            }
            canvas.restore()
        }
    }
}
