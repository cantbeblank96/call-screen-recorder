package com.callrecorder.screen.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.callrecorder.screen.MainActivity
import com.callrecorder.screen.R
import com.callrecorder.screen.databinding.FragmentLibraryBinding
import com.callrecorder.screen.mux.TranscodePreset
import com.callrecorder.screen.mux.VideoTranscoder
import com.callrecorder.screen.recorder.AppSettings
import com.callrecorder.screen.recorder.GallerySaver
import com.callrecorder.screen.recorder.RawVideoRecord
import com.callrecorder.screen.recorder.RecorderStateHolder
import com.callrecorder.screen.recorder.SavedVideoItem
import com.callrecorder.screen.recorder.VideoMetaStore
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class LibraryFragment : Fragment() {

    private var _binding: FragmentLibraryBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: VideoLibraryAdapter
    private var allVideos: List<SavedVideoItem> = emptyList()
    private var currentFilterKey: String = "ALL"

    private val hostActivity get() = requireActivity() as MainActivity

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLibraryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = VideoLibraryAdapter(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            onPlay = ::playVideo,
            onShare = ::shareVideo,
            onCompress = ::showCompressConvertDialog,
            onOpenMenu = ::showVideoBottomMenu,
            onSelectionChanged = { count ->
                if (_binding != null) {
                    binding.tvSelectedCount.text = getString(R.string.library_selected_count, count)
                }
            }
        )
        binding.rvVideos.layoutManager = LinearLayoutManager(requireContext())
        binding.rvVideos.adapter = adapter
        attachSwipeGestures()

        binding.btnRefreshLibrary.setOnClickListener { loadVideos() }
        binding.btnToggleMultiSelect.setOnClickListener {
            setMultiSelect(!adapter.isMultiSelectMode)
        }
        binding.btnExitMultiSelect.setOnClickListener { setMultiSelect(false) }
        binding.btnSelectAll.setOnClickListener { adapter.toggleSelectAll() }
        binding.btnBatchTag.setOnClickListener { showBatchTagDialog() }
        binding.btnBatchShare.setOnClickListener { batchShareSelected() }
        binding.btnBatchDelete.setOnClickListener { confirmBatchDelete() }

        binding.chipGroupFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: R.id.chipFilterAll
            currentFilterKey = when (id) {
                R.id.chipFilterAll -> "ALL"
                R.id.chipFilterReplay -> "REPLAY"
                R.id.chipFilterAuto -> "AUTO"
                R.id.chipFilterManual -> "MANUAL"
                R.id.chipFilterMerged -> "MERGED"
                else -> {
                    val chip = binding.chipGroupFilter.findViewById<Chip>(id)
                    chip?.tag as? String ?: "ALL"
                }
            }
            applyFilter()
        }
        binding.btnManageRawVideos.setOnClickListener { showRawVideosDialog() }

        loadVideos()
    }

    override fun onResume() {
        super.onResume()
        loadVideos()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun setMultiSelect(enabled: Boolean, initialVideoId: Long? = null) {
        adapter.setMultiSelectMode(enabled, initialVideoId)
        binding.cardMultiSelectBar.visibility = if (enabled) View.VISIBLE else View.GONE
        binding.btnToggleMultiSelect.text = getString(if (enabled) R.string.common_cancel else R.string.library_multi_select)
    }

    private fun attachSwipeGestures() {
        val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#12926C") }
        val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#37474F") }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 14f * resources.displayMetrics.scaledDensity
            isFakeBoldText = true
        }
        val radius = 14f * resources.displayMetrics.density

        val callback = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun isItemViewSwipeEnabled(): Boolean = !adapter.isMultiSelectMode

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                val itemView = viewHolder.itemView
                val pos = viewHolder.bindingAdapterPosition
                val item = adapter.getItemAt(pos)
                if (dX > 12f) {
                    val rect = RectF(itemView.left.toFloat(), itemView.top.toFloat(), itemView.left + dX, itemView.bottom.toFloat())
                    c.drawRoundRect(rect, radius, radius, rightPaint)
                    val pinned = item != null && VideoMetaStore.isPinned(requireContext(), item.id)
                    val label = getString(if (pinned) R.string.library_swipe_unpin else R.string.library_swipe_pin)
                    c.drawText(label, itemView.left + 24f * resources.displayMetrics.density, itemView.top + itemView.height / 2f + 10f, textPaint)
                } else if (dX < -12f) {
                    val rect = RectF(itemView.right + dX, itemView.top.toFloat(), itemView.right.toFloat(), itemView.bottom.toFloat())
                    c.drawRoundRect(rect, radius, radius, leftPaint)
                    val label = getString(R.string.library_swipe_quick)
                    val tw = textPaint.measureText(label)
                    c.drawText(label, itemView.right - tw - 20f * resources.displayMetrics.density, itemView.top + itemView.height / 2f + 10f, textPaint)
                }
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.bindingAdapterPosition
                val item = adapter.getItemAt(pos)
                adapter.notifyItemChanged(pos) // Snap card cleanly back into place
                if (item == null) return

                if (direction == ItemTouchHelper.RIGHT) {
                    val nowPinned = VideoMetaStore.togglePin(requireContext(), item.id)
                    toast(if (nowPinned) "已置顶：${item.displayName}" else "已取消置顶")
                    applyFilter()
                } else if (direction == ItemTouchHelper.LEFT) {
                    showQuickSwipeActionDialog(item)
                }
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(binding.rvVideos)
    }

    fun loadVideos() {
        if (_binding == null) return
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val videos = GallerySaver.listSavedVideos(ctx, 150)
            val rawFiles = GallerySaver.listRawVideos(ctx)
            val usedTags = VideoMetaStore.getAllUsedTags(ctx, videos.map { it.id })
            withContext(Dispatchers.Main) {
                if (_binding == null) return@withContext
                allVideos = videos
                val totalMb = videos.sumOf { it.sizeBytes } / (1024.0 * 1024.0)
                binding.tvLibrarySummary.text = getString(
                    R.string.library_summary,
                    videos.size,
                    "%.1f".format(totalMb),
                    GallerySaver.getCurrentRelativeDir(ctx)
                )

                if (rawFiles.isNotEmpty()) {
                    binding.btnManageRawVideos.visibility = View.VISIBLE
                    binding.btnManageRawVideos.text = getString(R.string.library_raw_entry_count, rawFiles.size)
                } else {
                    binding.btnManageRawVideos.visibility = View.GONE
                }
                rebuildDynamicTagChips(usedTags)
                applyFilter()
            }
        }
    }

    private fun rebuildDynamicTagChips(usedTags: List<String>) {
        val group = binding.chipGroupFilter
        // Remove previous dynamic tag chips (keep first 5 static chips)
        for (i in group.childCount - 1 downTo 5) {
            group.removeViewAt(i)
        }
        for (tag in usedTags) {
            val chip = Chip(requireContext(), null, com.google.android.material.R.attr.chipStyle).apply {
                id = View.generateViewId()
                isCheckable = true
                text = "#$tag"
                this.tag = "TAG:$tag"
                if (currentFilterKey == "TAG:$tag") isChecked = true
            }
            group.addView(chip)
        }
    }

    private fun applyFilter() {
        val ctx = requireContext()
        val filtered = when {
            currentFilterKey == "REPLAY" -> allVideos.filter { it.displayName.contains("Replay", ignoreCase = true) }
            currentFilterKey == "AUTO" -> allVideos.filter { it.displayName.contains("Auto", ignoreCase = true) }
            currentFilterKey == "MANUAL" -> allVideos.filter { it.displayName.contains("Shizuku", ignoreCase = true) }
            currentFilterKey == "MERGED" -> allVideos.filter {
                it.displayName.contains("Merged", ignoreCase = true) ||
                    it.displayName.contains("RawScreen", ignoreCase = true)
            }
            currentFilterKey.startsWith("TAG:") -> {
                val targetTag = currentFilterKey.removePrefix("TAG:")
                allVideos.filter { targetTag in VideoMetaStore.getTags(ctx, it.id) }
            }
            else -> allVideos
        }
        // Always sort pinned videos to the top, then newest first
        val sorted = filtered.sortedWith(
            compareByDescending<SavedVideoItem> { VideoMetaStore.isPinned(ctx, it.id) }
                .thenByDescending { it.dateAddedSec }
        )
        adapter.submitList(sorted)
        binding.tvEmptyLibrary.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showQuickSwipeActionDialog(item: SavedVideoItem) {
        val options = arrayOf(
            "压缩 / 转换格式（省空间）",
            getString(R.string.library_action_share),
            getString(R.string.library_action_rename),
            getString(R.string.library_action_tags),
            getString(R.string.library_action_details),
            getString(R.string.library_action_delete)
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(item.displayName)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showCompressConvertDialog(item)
                    1 -> shareVideo(item)
                    2 -> promptRenameVideo(item)
                    3 -> showManageTagsDialog(item)
                    4 -> showVideoDetailsDialog(item)
                    5 -> promptDeleteVideo(item)
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun showVideoBottomMenu(item: SavedVideoItem) {
        val ctx = requireContext()
        val sheet = BottomSheetDialog(ctx)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val pinned = VideoMetaStore.isPinned(ctx, item.id)
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(24))
        }

        val header = TextView(ctx).apply {
            text = item.displayName
            textSize = 15f
            paint.isFakeBoldText = true
            setPadding(0, 0, 0, dp(10))
        }
        container.addView(header)

        val actions = listOf(
            "压缩 / 转换格式（瘦身 · 提取音频）" to { showCompressConvertDialog(item) },
            getString(if (pinned) R.string.library_action_unpin else R.string.library_action_pin) to {
                val nowPinned = VideoMetaStore.togglePin(ctx, item.id)
                toast(getString(if (pinned) R.string.library_swipe_unpin else R.string.library_pinned_badge))
                applyFilter()
            },
            getString(R.string.library_action_tags) to { showManageTagsDialog(item) },
            getString(R.string.library_action_details) to { showVideoDetailsDialog(item) },
            getString(R.string.library_action_rename) to { promptRenameVideo(item) },
            getString(R.string.library_action_share) to { shareVideo(item) },
            getString(R.string.library_action_multiselect) to { setMultiSelect(true, item.id) },
            getString(R.string.library_action_delete) to { promptDeleteVideo(item) }
        )

        for ((label, action) in actions) {
            val tv = TextView(ctx).apply {
                text = label
                textSize = 14.5f
                setPadding(dp(6), dp(13), dp(6), dp(13))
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

    private fun showVideoDetailsDialog(item: SavedVideoItem) {
        val ctx = requireContext()
        val tags = VideoMetaStore.getTags(ctx, item.id)
        val pinned = VideoMetaStore.isPinned(ctx, item.id)
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(item.dateAddedSec * 1000L))
        val sizeMb = item.sizeBytes / (1024.0 * 1024.0)
        val durSec = item.durationMs / 1000L
        val localPath = item.getLocalAbsolutePath()

        val detail = buildString {
            append("文件名：${item.displayName}\n")
            append("本地路径：$localPath\n")
            append("文件大小：${"%.2f".format(sizeMb)} MB\n")
            append("视频时长：${String.format("%02d:%02d", durSec / 60, durSec % 60)}\n")
            if (item.resolution.isNotEmpty()) append("分辨率：${item.resolution}\n")
            append("创建时间：$dateStr\n")
            append("置顶状态：${if (pinned) "已置顶" else "未置顶"}\n")
            append("自定义标签：${if (tags.isEmpty()) "无" else tags.joinToString("、") { "#$it" }}")
        }

        MaterialAlertDialogBuilder(ctx)
            .setTitle(getString(R.string.library_details_title))
            .setMessage(detail)
            .setPositiveButton(getString(R.string.library_copy_path)) { _, _ ->
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("video_path", localPath))
                toast(getString(R.string.library_copy_path))
            }
            .setNegativeButton(getString(R.string.common_close), null)
            .show()
    }

    private fun showManageTagsDialog(item: SavedVideoItem) {
        val ctx = requireContext()
        val currentTags = VideoMetaStore.getTags(ctx, item.id).toMutableSet()
        val allCandidates = (VideoMetaStore.PRESET_TAGS + currentTags).distinct()
        val checked = BooleanArray(allCandidates.size) { allCandidates[it] in currentTags }

        MaterialAlertDialogBuilder(ctx)
            .setTitle("管理标签：${item.displayName}")
            .setMultiChoiceItems(allCandidates.map { "#$it" }.toTypedArray(), checked) { _, which, isChecked ->
                if (isChecked) currentTags.add(allCandidates[which]) else currentTags.remove(allCandidates[which])
            }
            .setPositiveButton("保存标签") { _, _ ->
                VideoMetaStore.setTags(ctx, item.id, currentTags)
                loadVideos()
                toast("标签已更新")
            }
            .setNeutralButton("+ 新增自定义标签") { _, _ ->
                showAddCustomTagDialog(listOf(item.id))
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAddCustomTagDialog(targetVideoIds: List<Long>) {
        val input = EditText(requireContext()).apply {
            hint = "例如：项目需求 / 重要证据 / 家人"
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("添加自定义标签")
            .setView(input)
            .setPositiveButton("添加") { _, _ ->
                val tag = input.text.toString().trim().removePrefix("#")
                if (tag.isNotEmpty()) {
                    targetVideoIds.forEach { VideoMetaStore.addTag(requireContext(), it, tag) }
                    loadVideos()
                    toast("已添加标签 #$tag")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showBatchTagDialog() {
        val selected = adapter.getSelectedItems()
        if (selected.isEmpty()) {
            toast("请先勾选至少一个视频")
            return
        }
        val items = (VideoMetaStore.PRESET_TAGS.map { "#$it" } + "+ 输入新标签...").toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("为已选 ${selected.size} 个视频批量打标签")
            .setItems(items) { _, which ->
                if (which == VideoMetaStore.PRESET_TAGS.size) {
                    showAddCustomTagDialog(selected.map { it.id })
                } else {
                    val chosen = VideoMetaStore.PRESET_TAGS[which]
                    selected.forEach { VideoMetaStore.addTag(requireContext(), it.id, chosen) }
                    loadVideos()
                    setMultiSelect(false)
                    toast("已为 ${selected.size} 个视频添加 #$chosen")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun batchShareSelected() {
        val selected = adapter.getSelectedItems()
        if (selected.isEmpty()) {
            toast("请先勾选至少一个视频")
            return
        }
        try {
            val uris = ArrayList<Uri>(selected.map { it.uri })
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "video/mp4"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "批量分享 ${selected.size} 个视频"))
        } catch (_: Throwable) {
            toast("批量分享失败")
        }
    }

    private fun confirmBatchDelete() {
        val selected = adapter.getSelectedItems()
        if (selected.isEmpty()) {
            toast("请先勾选至少一个视频")
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("批量删除")
            .setMessage("确定要永久删除已选的 ${selected.size} 个视频吗？（将同时从系统相册移除）")
            .setPositiveButton("确认删除") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    var deleted = 0
                    for (item in selected) {
                        if (GallerySaver.deleteVideo(requireContext().applicationContext, item.uri)) {
                            VideoMetaStore.removeMeta(requireContext().applicationContext, item.id)
                            deleted++
                        }
                    }
                    withContext(Dispatchers.Main) {
                        setMultiSelect(false)
                        loadVideos()
                        toast("已删除 $deleted 个视频")
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun playVideo(item: SavedVideoItem) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(item.uri, "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Throwable) {
            toast("未找到可用的视频播放器")
        }
    }

    private fun shareVideo(item: SavedVideoItem) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, item.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "分享录屏视频"))
        } catch (_: Throwable) {
            toast("分享失败")
        }
    }

    private fun promptRenameVideo(item: SavedVideoItem) {
        val input = EditText(requireContext()).apply {
            setText(item.displayName.removeSuffix(".mp4"))
            selectAll()
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("重命名视频")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                        val ok = GallerySaver.renameVideo(requireContext().applicationContext, item.uri, newName)
                        withContext(Dispatchers.Main) {
                            toast(if (ok) "重命名成功" else "重命名失败")
                            loadVideos()
                        }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun promptDeleteVideo(item: SavedVideoItem) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("删除视频")
            .setMessage("确定要永久删除「${item.displayName}」吗？（将同时从系统相册移除）")
            .setPositiveButton("删除") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val ok = GallerySaver.deleteVideo(requireContext().applicationContext, item.uri)
                    if (ok) VideoMetaStore.removeMeta(requireContext().applicationContext, item.id)
                    withContext(Dispatchers.Main) {
                        toast(if (ok) "已删除" else "删除失败")
                        loadVideos()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showRawVideosDialog() {
        val rawFiles = GallerySaver.listRawVideos(requireContext())
        if (rawFiles.isEmpty()) return
        val labels = rawFiles.map { f ->
            "${f.name} (${"%.1f".format(f.length() / (1024.0 * 1024.0))} MB)"
        }.toTypedArray()

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("选择方案 A 无声原片")
            .setItems(labels) { _, which ->
                showRawFileActionDialog(rawFiles[which])
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showRawFileActionDialog(file: File) {
        val record = RawVideoRecord(
            filePath = file.absolutePath,
            fileName = file.name,
            startWallTimeMs = file.lastModified() - 10_000L,
            endWallTimeMs = file.lastModified(),
            durationMs = 10_000L
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(file.name)
            .setItems(arrayOf("挑选系统通话录音合成", "手动选择音频文件合成", "删除该无声原片")) { _, which ->
                when (which) {
                    0 -> {
                        RecorderStateHolder.update { it.copy(pendingRawVideo = record) }
                        hostActivity.showSystemRecordingPickerDialog()
                    }
                    1 -> {
                        RecorderStateHolder.update { it.copy(pendingRawVideo = record) }
                        hostActivity.launchManualAudioPicker()
                    }
                    2 -> {
                        file.delete()
                        loadVideos()
                        toast("已删除原片")
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCompressConvertDialog(item: SavedVideoItem) {
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val origMb = item.sizeBytes / (1024.0 * 1024.0)
        val presets = TranscodePreset.entries
        var selectedIdx = 0

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }

        val infoTv = TextView(ctx).apply {
            val durSec = (item.durationMs / 1000L).coerceAtLeast(0L)
            val freeGb = AppSettings.getAvailableStorageBytes() / (1024.0 * 1024.0 * 1024.0)
            text = "原文件：${item.displayName}\n当前大小：%.1f MB · 时长 %02d:%02d · 手机剩余 %.1f GB".format(
                origMb, durSec / 60, durSec % 60, freeGb
            )
            textSize = 12.5f
            alpha = 0.82f
            setPadding(0, 0, 0, dp(10))
        }
        root.addView(infoTv)

        val radioGroup = RadioGroup(ctx).apply {
            orientation = RadioGroup.VERTICAL
        }
        presets.forEachIndexed { idx, preset ->
            val rb = RadioButton(ctx).apply {
                id = View.generateViewId()
                text = "${preset.title}\n${preset.subtitle}"
                textSize = 13f
                setPadding(dp(6), dp(8), dp(4), dp(8))
                tag = idx
                isChecked = idx == 0
            }
            radioGroup.addView(rb)
        }
        radioGroup.setOnCheckedChangeListener { group, checkedId ->
            val btn = group.findViewById<RadioButton>(checkedId)
            selectedIdx = (btn?.tag as? Int) ?: 0
        }
        root.addView(radioGroup)

        val cbDeleteOrig = CheckBox(ctx).apply {
            text = "转换成功后删除原大文件以释放空间"
            textSize = 13f
            isChecked = false
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(cbDeleteOrig)

        MaterialAlertDialogBuilder(ctx)
            .setTitle("视频压缩与格式转换")
            .setView(root)
            .setPositiveButton("开始处理") { _, _ ->
                runTranscodeJob(item, presets[selectedIdx], cbDeleteOrig.isChecked)
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun runTranscodeJob(
        item: SavedVideoItem,
        preset: TranscodePreset,
        deleteOriginalOnSuccess: Boolean
    ) {
        val ctx = requireContext()
        val appCtx = ctx.applicationContext
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val cancelled = AtomicBoolean(false)

        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(10))
        }
        val tvStatus = TextView(ctx).apply {
            text = "正在准备硬件引擎（${preset.title}）…"
            textSize = 13.5f
            setPadding(0, 0, 0, dp(10))
        }
        val progressBar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = 0
        }
        val tvPct = TextView(ctx).apply {
            text = "0%"
            textSize = 12.5f
            alpha = 0.75f
            setPadding(0, dp(6), 0, 0)
        }
        box.addView(tvStatus)
        box.addView(progressBar)
        box.addView(tvPct)

        val progressDialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(if (preset.isAudioOnly) "正在提取纯语音音频" else "正在硬件压缩视频")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("取消") { _, _ ->
                cancelled.set(true)
            }
            .show()

        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val baseName = item.displayName.substringBeforeLast('.')
            val ext = if (preset.isAudioOnly) "m4a" else "mp4"
            val outDisplayName = "${baseName}${preset.suffix}.$ext"
            val tmpFile = File(appCtx.cacheDir, "transcode_${System.currentTimeMillis()}.$ext")

            val result = VideoTranscoder.transcode(
                context = appCtx,
                inputUri = item.uri,
                outputFile = tmpFile,
                preset = preset,
                isCancelled = { cancelled.get() },
                onProgress = { pct ->
                    activity?.runOnUiThread {
                        if (progressDialog.isShowing) {
                            progressBar.progress = pct
                            tvPct.text = "$pct%"
                            tvStatus.text = if (preset.isAudioOnly) {
                                "正在无损封装语音轨…"
                            } else {
                                "正在硬解硬编压缩（保留原音质）…"
                            }
                        }
                    }
                }
            )

            var savedUri: Uri? = null
            var deletedOrig = false
            if (result.ok && result.outputFile != null) {
                savedUri = if (preset.isAudioOnly) {
                    GallerySaver.saveAudioToMusic(appCtx, result.outputFile, outDisplayName)
                } else {
                    GallerySaver.saveVideoToGallery(appCtx, result.outputFile, outDisplayName)
                }
                if (savedUri != null && deleteOriginalOnSuccess) {
                    deletedOrig = GallerySaver.deleteVideo(appCtx, item.uri)
                    if (deletedOrig) VideoMetaStore.removeMeta(appCtx, item.id)
                }
            }
            tmpFile.delete()

            withContext(Dispatchers.Main) {
                if (progressDialog.isShowing) progressDialog.dismiss()
                if (!isAdded) return@withContext

                if (cancelled.get()) {
                    toast("已取消处理")
                    return@withContext
                }
                if (!result.ok || savedUri == null) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle("处理未完成")
                        .setMessage(result.error.ifEmpty { "保存到媒体库失败，请检查剩余空间是否充足。" })
                        .setPositiveButton("确定", null)
                        .show()
                    return@withContext
                }

                val origMb = item.sizeBytes / (1024.0 * 1024.0)
                val newMb = result.outputSizeBytes / (1024.0 * 1024.0)
                val savedPct = if (item.sizeBytes > 0L) {
                    ((1.0 - result.outputSizeBytes.toDouble() / item.sizeBytes.toDouble()) * 100.0)
                } else 0.0
                val savedPathHint = if (preset.isAudioOnly) {
                    "/storage/emulated/0/Music/CallScreenRecorder/$outDisplayName"
                } else {
                    "/storage/emulated/0/${GallerySaver.getCurrentRelativeDir(appCtx)}/$outDisplayName"
                }

                val summary = buildString {
                    append("输出文件：$outDisplayName\n")
                    append("编码规格：${result.actualCodecLabel}\n")
                    append("体积变化：%.2f MB → %.2f MB".format(origMb, newMb))
                    if (savedPct > 0.5) append("（节省 %.1f%%）\n".format(savedPct)) else append("\n")
                    append("保存位置：$savedPathHint")
                    if (deletedOrig) append("\n已自动删除原大文件，释放 %.1f MB 空间。".format(origMb))
                }

                loadVideos()
                val mime = if (preset.isAudioOnly) "audio/mp4" else "video/mp4"
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(if (preset.isAudioOnly) "纯语音音频提取完成" else "视频压缩完成")
                    .setMessage(summary)
                    .setPositiveButton("分享") { _, _ ->
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = mime
                            putExtra(Intent.EXTRA_STREAM, savedUri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(intent, "分享文件"))
                    }
                    .setNeutralButton("播放") { _, _ ->
                        try {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(savedUri, mime)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            startActivity(intent)
                        } catch (_: Throwable) {
                            toast("未找到可播放此格式的播放器")
                        }
                    }
                    .setNegativeButton("完成", null)
                    .show()
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }
}
