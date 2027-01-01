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
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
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
import com.callrecorder.screen.i18n.L10n
import com.callrecorder.screen.i18n.tr
import com.callrecorder.screen.mux.MediaProcessJob
import com.callrecorder.screen.mux.MediaProcessService
import com.callrecorder.screen.mux.MediaProcessStateHolder
import com.callrecorder.screen.mux.ProcessJobKind
import com.callrecorder.screen.mux.TranscodePreset
import com.callrecorder.screen.recorder.AppSettings
import com.callrecorder.screen.recorder.DeleteNodeOutcome
import com.callrecorder.screen.recorder.GallerySaver
import com.callrecorder.screen.recorder.RawVideoRecord
import com.callrecorder.screen.recorder.RecorderStateHolder
import com.callrecorder.screen.recorder.VideoGroup
import com.callrecorder.screen.recorder.VideoMetaStore
import com.callrecorder.screen.recorder.VideoNode
import com.callrecorder.screen.recorder.VideoTreeStore
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class LibraryFragment : Fragment() {

    private enum class SortMode {
        NEWEST,
        LARGEST,
        LONGEST;

        fun label(context: Context): String = when (this) {
            NEWEST -> context.tr("最新", "Newest", "最新")
            LARGEST -> context.tr("最大", "Largest", "最大")
            LONGEST -> context.tr("最长", "Longest", "最長")
        }
    }

    private var _binding: FragmentLibraryBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: VideoLibraryAdapter
    private var allGroups: List<VideoGroup> = emptyList()
    private var currentFilterKey: String = "ALL"
    private var searchQuery: String = ""
    private var groupByDate: Boolean = true
    private var sortMode: SortMode = SortMode.NEWEST
    private var lastHandledProcessEventId: Long = 0L
    private val deepTreePromptedRootIds = HashSet<String>()
    private var pendingDeleteConsentNodeId: String? = null

    private val deleteConsentLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        val nodeId = pendingDeleteConsentNodeId
        pendingDeleteConsentNodeId = null
        if (res.resultCode == android.app.Activity.RESULT_OK && nodeId != null) {
            toast(tr("已通过系统授权删除文件", "File deleted via system permission", "已透過系統授權刪除檔案"))
            loadVideos()
        } else if (nodeId != null) {
            toast(tr("未获得系统删除授权", "System delete permission denied", "未取得系統刪除授權"))
        }
    }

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
            onPlayNode = ::playNode,
            onCompressNode = ::showCompressConvertDialog,
            onTrimNode = ::openTrimDialog,
            onMosaicNode = ::openMosaicEditor,
            onOpenNodeMenu = ::showNodeBottomMenu,
            onPurgeEmptyNode = ::confirmPurgeEmptyNode,
            onOpenTreeCanvas = ::openTreeCanvas,
            onDeepTreeViewing = ::maybePromptDeepTreeCanvas,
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
        binding.btnToggleMultiSelect.setOnClickListener { setMultiSelect(!adapter.isMultiSelectMode) }
        binding.btnExitMultiSelect.setOnClickListener { setMultiSelect(false) }
        binding.btnSelectAll.setOnClickListener { adapter.toggleSelectAll() }
        binding.btnBatchTag.setOnClickListener { showBatchTagDialog() }
        binding.btnBatchShare.setOnClickListener { batchShareSelected() }
        binding.btnBatchDelete.setOnClickListener { confirmBatchDelete() }

        // Live search by text / #tag / date / opType
        binding.etLibrarySearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                binding.btnClearSearch.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
                applyFilterAndBuildRows()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.btnClearSearch.setOnClickListener {
            binding.etLibrarySearch.setText("")
        }

        // Date grouping toggle
        binding.btnToggleDateGroup.setOnClickListener {
            groupByDate = !groupByDate
            binding.btnToggleDateGroup.text = if (groupByDate) {
                tr("📅 按日期", "📅 By Date", "📅 按日期")
            } else {
                tr("📅 不分组", "📅 Ungrouped", "📅 不分組")
            }
            applyFilterAndBuildRows()
        }

        // Sort mode picker
        binding.btnSortMode.setOnClickListener {
            val modes = SortMode.entries
            val cur = modes.indexOf(sortMode).coerceAtLeast(0)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(tr("排序", "Sort", "排序"))
                .setSingleChoiceItems(modes.map { it.label(requireContext()) }.toTypedArray(), cur) { d, which ->
                    sortMode = modes[which]
                    binding.btnSortMode.text = "⇅ ${sortMode.label(requireContext())}"
                    applyFilterAndBuildRows()
                    d.dismiss()
                }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
        }

        // Filter chips (All, Pinned, Has Tree, dynamic #Tags)
        binding.chipGroupFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: R.id.chipFilterAll
            currentFilterKey = when (id) {
                R.id.chipFilterAll -> "ALL"
                R.id.chipFilterPinned -> "PINNED"
                R.id.chipFilterHasTree -> "HAS_TREE"
                else -> {
                    val chip = binding.chipGroupFilter.findViewById<Chip>(id)
                    chip?.tag as? String ?: "ALL"
                }
            }
            applyFilterAndBuildRows()
        }

        binding.btnCancelBgProcess.setOnClickListener {
            MediaProcessService.cancelCurrentAndQueue(requireContext())
            toast(tr("正在取消后台任务…", "Cancelling background task…", "正在取消背景任務…"))
        }

        binding.btnManageRawVideos.setOnClickListener { showRawVideosDialog() }

        observeBackgroundProcessor()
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

    private fun observeBackgroundProcessor() {
        viewLifecycleOwner.lifecycleScope.launch {
            MediaProcessStateHolder.state.collectLatest { st ->
                if (_binding == null) return@collectLatest
                if (st.isRunning) {
                    binding.cardBgProcess.visibility = View.VISIBLE
                    val qText = if (st.queuedCount > 0) tr(" · 排队 +${st.queuedCount}", " · +${st.queuedCount} queued", " · 排隊 +${st.queuedCount}") else ""
                    binding.tvBgProcessTitle.text = "⚙️ ${st.activeTitle} ${st.progress}%$qText"
                    binding.tvBgProcessFile.text = st.activeFileName
                    binding.pbBgProcess.progress = st.progress
                } else {
                    binding.cardBgProcess.visibility = View.GONE
                }

                val done = st.lastCompleted
                if (done != null && done.eventId != lastHandledProcessEventId) {
                    lastHandledProcessEventId = done.eventId
                    loadVideos()
                    toast(if (done.ok) "✅ ${done.title}" else done.summary)
                }
            }
        }
    }

    private fun setMultiSelect(enabled: Boolean, initialRootId: String? = null) {
        adapter.setMultiSelectMode(enabled, initialRootId)
        binding.cardMultiSelectBar.visibility = if (enabled) View.VISIBLE else View.GONE
        binding.btnToggleMultiSelect.text = getString(if (enabled) R.string.common_cancel else R.string.library_multi_select)
    }

    private fun attachSwipeGestures() {
        val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#12926C") }
        val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#37474F") }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 14f * resources.displayMetrics.density
            isFakeBoldText = true
        }
        val radius = 14f * resources.displayMetrics.density

        val callback = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun getSwipeDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
                if (adapter.isMultiSelectMode) return 0
                val pos = viewHolder.bindingAdapterPosition
                return if (adapter.isGroupRow(pos)) super.getSwipeDirs(recyclerView, viewHolder) else 0
            }

            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean = false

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
                val group = adapter.getGroupAt(viewHolder.bindingAdapterPosition)
                if (dX > 12f && group != null) {
                    val rect = RectF(itemView.left.toFloat(), itemView.top.toFloat(), itemView.left + dX, itemView.bottom.toFloat())
                    c.drawRoundRect(rect, radius, radius, rightPaint)
                    val label = if (group.isPinned) tr("取消置顶", "Unpin", "取消置頂") else tr("置顶", "Pin", "置頂")
                    c.drawText(label, itemView.left + 24f * resources.displayMetrics.density, itemView.top + itemView.height / 2f + 10f, textPaint)
                } else if (dX < -12f && group != null) {
                    val rect = RectF(itemView.right + dX, itemView.top.toFloat(), itemView.right.toFloat(), itemView.bottom.toFloat())
                    c.drawRoundRect(rect, radius, radius, leftPaint)
                    val label = tr("更多操作", "More", "更多操作")
                    val tw = textPaint.measureText(label)
                    c.drawText(label, itemView.right - tw - 20f * resources.displayMetrics.density, itemView.top + itemView.height / 2f + 10f, textPaint)
                }
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.bindingAdapterPosition
                val group = adapter.getGroupAt(pos)
                adapter.notifyItemChanged(pos)
                if (group == null) return

                if (direction == ItemTouchHelper.RIGHT) {
                    val nowPinned = VideoTreeStore.toggleGroupPin(requireContext(), group.rootNode)
                    toast(
                        if (nowPinned) {
                            tr("已置顶：${group.rootNode.displayName}", "Pinned: ${group.rootNode.displayName}", "已置頂：${group.rootNode.displayName}")
                        } else {
                            tr("已取消置顶", "Unpinned", "已取消置頂")
                        }
                    )
                    loadVideos()
                } else if (direction == ItemTouchHelper.LEFT) {
                    val rootChildren = group.treeEntries.firstOrNull()?.childCount ?: 0
                    showNodeBottomMenu(group, group.rootNode, rootChildren)
                }
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(binding.rvVideos)
    }

    fun loadVideos() {
        if (_binding == null) return
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val groups = VideoTreeStore.syncAndBuildGroups(ctx)
            val rawFiles = GallerySaver.listRawVideos(ctx)
            val usedTags = VideoTreeStore.getAllUsedTags(groups)
            withContext(Dispatchers.Main) {
                if (_binding == null) return@withContext
                allGroups = groups
                val totalLiveFiles = groups.sumOf { it.liveFileCount }
                val totalMb = groups.sumOf { it.totalLiveSizeBytes } / (1024.0 * 1024.0)
                binding.tvLibrarySummary.text = tr(
                    "%d 组 · %d 个文件 · %.1f MB",
                    "%d groups · %d files · %.1f MB",
                    "%d 組 · %d 個檔案 · %.1f MB"
                ).format(groups.size, totalLiveFiles, totalMb)

                if (rawFiles.isNotEmpty()) {
                    binding.btnManageRawVideos.visibility = View.VISIBLE
                    binding.btnManageRawVideos.text = getString(R.string.library_raw_entry_count, rawFiles.size)
                } else {
                    binding.btnManageRawVideos.visibility = View.GONE
                }
                rebuildDynamicTagChips(usedTags)
                applyFilterAndBuildRows()
            }
        }
    }

    private fun rebuildDynamicTagChips(usedTags: List<String>) {
        val group = binding.chipGroupFilter
        // Keep first 3 static chips (All, Pinned, HasTree)
        for (i in group.childCount - 1 downTo 3) {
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

    private fun applyFilterAndBuildRows() {
        val q = searchQuery.lowercase(Locale.getDefault()).removePrefix("#")
        val dateDayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)

        val filtered = allGroups.filter { g ->
            val passChip = when {
                currentFilterKey == "PINNED" -> g.isPinned
                currentFilterKey == "HAS_TREE" -> g.totalNodeCount > 1
                currentFilterKey.startsWith("TAG:") -> {
                    val target = currentFilterKey.removePrefix("TAG:")
                    target in g.groupTags
                }
                else -> true
            }
            if (!passChip) return@filter false
            if (q.isEmpty()) return@filter true

            val dateText = dateDayFmt.format(Date(g.sortTimestampSec * 1000L))
            val matchName = g.flatNodes.any { it.displayName.lowercase(Locale.getDefault()).contains(q) }
            val matchTag = g.groupTags.any { it.lowercase(Locale.getDefault()).contains(q) }
            val matchOp = g.flatNodes.any {
                it.opType.localizedLabel(requireContext()).lowercase(Locale.getDefault()).contains(q) ||
                    it.opType.badgeLabel.lowercase(Locale.getDefault()).contains(q) ||
                    it.opDetail.lowercase(Locale.getDefault()).contains(q)
            }
            val matchDate = dateText.contains(q)
            matchName || matchTag || matchOp || matchDate
        }

        val comparator: Comparator<VideoGroup> = when (sortMode) {
            SortMode.NEWEST -> compareByDescending<VideoGroup> { it.isPinned }.thenByDescending { it.sortTimestampSec }
            SortMode.LARGEST -> compareByDescending<VideoGroup> { it.isPinned }.thenByDescending { it.totalLiveSizeBytes }
            SortMode.LONGEST -> compareByDescending<VideoGroup> { it.isPinned }.thenByDescending { it.maxDurationMs }
        }
        val sorted = filtered.sortedWith(comparator)

        val outRows = mutableListOf<LibraryListRow>()
        if (groupByDate && sortMode == SortMode.NEWEST) {
            val buckets = LinkedHashMap<String, MutableList<VideoGroup>>()
            for (g in sorted) {
                val bucketLabel = if (g.isPinned) tr("📌 已置顶", "📌 Pinned", "📌 已置頂") else computeDateBucketLabel(g.sortTimestampSec)
                buckets.getOrPut(bucketLabel) { mutableListOf() }.add(g)
            }
            for ((label, list) in buckets) {
                val mb = list.sumOf { it.totalLiveSizeBytes } / (1024.0 * 1024.0)
                outRows.add(LibraryListRow.DateHeader(label, list.size, mb))
                list.forEach { outRows.add(LibraryListRow.GroupRow(it)) }
            }
        } else {
            sorted.forEach { outRows.add(LibraryListRow.GroupRow(it)) }
        }

        adapter.submitRows(outRows)
        binding.tvEmptyLibrary.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
        binding.tvEmptyLibrary.text = if (searchQuery.isNotEmpty()) {
            tr(
                "未找到与“$searchQuery”匹配的录像或标签",
                "No recordings or tags matching \"$searchQuery\"",
                "找不到與「$searchQuery」相符的錄影或標籤"
            )
        } else {
            getString(R.string.library_empty)
        }
    }

    private fun computeDateBucketLabel(epochSec: Long): String {
        val nowCal = Calendar.getInstance()
        val itemCal = Calendar.getInstance().apply { timeInMillis = epochSec * 1000L }

        val sameYear = nowCal.get(Calendar.YEAR) == itemCal.get(Calendar.YEAR)
        val dayDiff = nowCal.get(Calendar.DAY_OF_YEAR) - itemCal.get(Calendar.DAY_OF_YEAR)
        return when {
            sameYear && dayDiff == 0 -> tr("今天", "Today", "今天")
            sameYear && dayDiff == 1 -> tr("昨天", "Yesterday", "昨天")
            sameYear && dayDiff in 2..6 -> tr("最近 7 天", "Last 7 Days", "最近 7 天")
            else -> if (L10n.isEn(requireContext())) {
                SimpleDateFormat("MMM yyyy", Locale.US).format(Date(epochSec * 1000L))
            } else {
                SimpleDateFormat("yyyy 年 MM 月", Locale.CHINA).format(Date(epochSec * 1000L))
            }
        }
    }

    private fun showNodeBottomMenu(group: VideoGroup, node: VideoNode, childCount: Int) {
        val ctx = requireContext()
        val sheet = BottomSheetDialog(ctx)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(24))
        }

        val header = TextView(ctx).apply {
            text = if (node.isEmptyNode) {
                tr("⬜ [空节点] ${node.displayName}", "⬜ [Empty] ${node.displayName}", "⬜ [空節點] ${node.displayName}")
            } else {
                node.displayName
            }
            textSize = 15f
            paint.isFakeBoldText = true
            setPadding(0, 0, 0, dp(10))
        }
        container.addView(header)

        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (group.totalNodeCount > 1) {
            actions.add(tr("🗺️ 全屏看树", "🗺️ Fullscreen Tree", "🗺️ 全螢幕看樹") to {
                openTreeCanvas(group)
            })
        }
        if (node.isEmptyNode) {
            if (childCount > 0) {
                actions.add(tr("ℹ️ 空节点说明", "ℹ️ About Empty Node", "ℹ️ 空節點說明") to {
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle(tr("空节点说明", "About Empty Node", "空節點說明"))
                        .setMessage(
                            tr(
                                "原文件已删除，下方还有 $childCount 个衍生版本。清空所有衍生版本后即可移除此节点。",
                                "Original file deleted. $childCount derived version(s) remain below. Remove all derived versions to delete this node.",
                                "原檔案已刪除，下方還有 $childCount 個衍生版本。清空所有衍生版本後即可移除此節點。"
                            )
                        )
                        .setPositiveButton(tr("知道了", "Got it", "知道了"), null)
                        .show()
                })
            } else {
                actions.add(tr("🗑️ 移除空节点", "🗑️ Remove Empty Node", "🗑️ 移除空節點") to { confirmPurgeEmptyNode(node) })
            }
            if (node.nodeId == group.rootNode.nodeId) {
                actions.add(
                    (if (group.isPinned) tr("📌 取消置顶", "📌 Unpin", "📌 取消置頂") else tr("📌 置顶", "📌 Pin", "📌 置頂")) to {
                        VideoTreeStore.toggleGroupPin(ctx, group.rootNode)
                        loadVideos()
                    }
                )
            }
            actions.add(tr("🏷️ 标签", "🏷️ Tags", "🏷️ 標籤") to { showManageTagsDialog(node) })
        } else {
            actions.add(tr("▶️ 播放", "▶️ Play", "▶️ 播放") to { playNode(node) })
            if (!node.isAudio) {
                actions.add(tr("🗜️ 压缩与转换", "🗜️ Compress & Convert", "🗜️ 壓縮與轉換") to { showCompressConvertDialog(node) })
                actions.add(tr("✂️ 剪辑", "✂️ Trim", "✂️ 剪輯") to { openTrimDialog(node) })
                actions.add(tr("🔲 打码", "🔲 Blur", "🔲 打碼") to { openMosaicEditor(node) })
            }
            if (node.nodeId == group.rootNode.nodeId) {
                actions.add(
                    (if (group.isPinned) tr("📌 取消置顶", "📌 Unpin", "📌 取消置頂") else tr("📌 置顶", "📌 Pin", "📌 置頂")) to {
                        val nowPinned = VideoTreeStore.toggleGroupPin(ctx, group.rootNode)
                        toast(if (nowPinned) tr("已置顶", "Pinned", "已置頂") else tr("已取消置顶", "Unpinned", "已取消置頂"))
                        loadVideos()
                    }
                )
            }
            actions.add(tr("🏷️ 标签", "🏷️ Tags", "🏷️ 標籤") to { showManageTagsDialog(node) })
            actions.add(tr("ℹ️ 详情", "ℹ️ Details", "ℹ️ 詳情") to { showNodeDetailsDialog(group, node, childCount) })
            actions.add(tr("✏️ 重命名", "✏️ Rename", "✏️ 重新命名") to { promptRenameNode(node) })
            actions.add(tr("📤 分享", "📤 Share", "📤 分享") to { shareNode(node) })
            actions.add(tr("☑️ 多选", "☑️ Select", "☑️ 多選") to { setMultiSelect(true, group.rootNode.nodeId) })
            val delLabel = if (childCount > 0) {
                tr("🗑️ 删除原文件", "🗑️ Delete Original", "🗑️ 刪除原檔案")
            } else {
                tr("🗑️ 删除", "🗑️ Delete", "🗑️ 刪除")
            }
            actions.add(delLabel to { promptDeleteNode(node, childCount) })
        }

        for ((label, action) in actions) {
            val tv = TextView(ctx).apply {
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

    private fun showCompressConvertDialog(node: VideoNode) {
        val uri = node.parsedUri() ?: return
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val origMb = node.sizeBytes / (1024.0 * 1024.0)
        val presets = TranscodePreset.entries
        var selectedIdx = 0

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }

        val infoTv = TextView(ctx).apply {
            val durSec = (node.durationMs / 1000L).coerceAtLeast(0L)
            val freeGb = AppSettings.getAvailableStorageBytes() / (1024.0 * 1024.0 * 1024.0)
            text = tr(
                "${node.displayName}\n%.1f MB · %02d:%02d · 剩余空间 %.1f GB",
                "${node.displayName}\n%.1f MB · %02d:%02d · %.1f GB free",
                "${node.displayName}\n%.1f MB · %02d:%02d · 剩餘空間 %.1f GB"
            ).format(origMb, durSec / 60, durSec % 60, freeGb)
            textSize = 12.5f
            alpha = 0.82f
            setPadding(0, 0, 0, dp(10))
        }
        root.addView(infoTv)

        val radioGroup = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
        presets.forEachIndexed { idx, preset ->
            val rb = RadioButton(ctx).apply {
                id = View.generateViewId()
                text = "${preset.localizedTitle(ctx)}\n${preset.localizedSubtitle(ctx)}"
                textSize = 13f
                setPadding(dp(6), dp(8), dp(4), dp(8))
                tag = idx
                isChecked = idx == 0
            }
            radioGroup.addView(rb)
        }
        radioGroup.setOnCheckedChangeListener { group, checkedId ->
            selectedIdx = (group.findViewById<RadioButton>(checkedId)?.tag as? Int) ?: 0
        }
        root.addView(radioGroup)

        val cbDeleteOrig = CheckBox(ctx).apply {
            text = tr("完成后删除原文件", "Delete original when done", "完成後刪除原檔案")
            textSize = 12.5f
            isChecked = false
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(cbDeleteOrig)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(tr("压缩与转换", "Compress & Convert", "壓縮與轉換"))
            .setView(root)
            .setPositiveButton(tr("开始处理", "Start", "開始處理")) { _, _ ->
                MediaProcessService.enqueue(
                    ctx,
                    MediaProcessJob(
                        parentNodeId = node.nodeId,
                        inputUri = uri,
                        sourceDisplayName = node.displayName,
                        sourceSizeBytes = node.sizeBytes,
                        deleteOriginalOnSuccess = cbDeleteOrig.isChecked,
                        kind = ProcessJobKind.Compress(presets[selectedIdx])
                    )
                )
                toast(tr("已开始后台处理", "Processing in background", "已開始背景處理"))
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun openTrimDialog(node: VideoNode) {
        VideoTrimDialog.show(requireContext(), viewLifecycleOwner.lifecycleScope, node)
    }

    private fun openTreeCanvas(group: VideoGroup) {
        startActivity(VideoTreeCanvasActivity.createIntent(requireContext(), group.rootNode.nodeId))
    }

    private fun maybePromptDeepTreeCanvas(group: VideoGroup) {
        if (group.maxDepth < 3) return
        val rootId = group.rootNode.nodeId
        if (rootId in deepTreePromptedRootIds) return
        deepTreePromptedRootIds.add(rootId)

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(tr("切换到全屏看树？", "Open Fullscreen Tree?", "切換到全螢幕看樹？"))
            .setMessage(
                tr(
                    "当前录像组有 ${group.totalNodeCount} 个版本、${group.maxDepth + 1} 层，全屏画板支持拖动与双指缩放，浏览更清晰。",
                    "This group has ${group.totalNodeCount} versions across ${group.maxDepth + 1} levels. Drag and pinch-zoom in Fullscreen Tree for a clearer view.",
                    "目前錄影組有 ${group.totalNodeCount} 個版本、${group.maxDepth + 1} 層，全螢幕畫布支援拖曳與雙指縮放，瀏覽更清晰。"
                )
            )
            .setPositiveButton(tr("全屏看树", "Fullscreen Tree", "全螢幕看樹")) { _, _ ->
                openTreeCanvas(group)
            }
            .setNegativeButton(tr("暂不", "Not Now", "暫不"), null)
            .show()
    }

    private fun openMosaicEditor(node: VideoNode) {
        if (node.isEmptyNode || node.isAudio) {
            toast(tr("仅支持对有效视频进行区域打码", "Only valid videos can be blurred", "僅支援對有效影片進行區域打碼"))
            return
        }
        startActivity(VideoMosaicEditorActivity.createIntent(requireContext(), node))
    }

    private fun showNodeDetailsDialog(group: VideoGroup, node: VideoNode, childCount: Int) {
        val ctx = requireContext()
        val tags = VideoTreeStore.getNodeTags(ctx, node)
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(node.createdAtSec * 1000L))
        val sizeMb = node.sizeBytes / (1024.0 * 1024.0)
        val durSec = (node.durationMs / 1000L).coerceAtLeast(0L)
        val localPath = node.localAbsolutePath()

        val detail = buildString {
            val opLabel = node.opType.localizedLabel(ctx)
            val opDetailSuffix = if (node.opDetail.isNotEmpty()) tr("（${node.opDetail}）", " (${node.opDetail})", "（${node.opDetail}）") else ""
            append(tr("文件名：${node.displayName}\n", "Name: ${node.displayName}\n", "檔名：${node.displayName}\n"))
            append(tr("节点类型：$opLabel$opDetailSuffix\n", "Type: $opLabel$opDetailSuffix\n", "節點類型：$opLabel$opDetailSuffix\n"))
            append(
                tr(
                    "直接子节点数：$childCount 个 · 所属录像组共 ${group.totalNodeCount} 个节点\n",
                    "Children: $childCount · Total in group: ${group.totalNodeCount}\n",
                    "直接子節點數：$childCount 個 · 所屬錄影組共 ${group.totalNodeCount} 個節點\n"
                )
            )
            append(tr("本地路径：$localPath\n", "Path: $localPath\n", "本機路徑：$localPath\n"))
            append(tr("文件大小：%.2f MB\n", "Size: %.2f MB\n", "檔案大小：%.2f MB\n").format(sizeMb))
            val durStr = String.format("%02d:%02d", durSec / 60, durSec % 60)
            append(tr("媒体时长：$durStr\n", "Duration: $durStr\n", "媒體時長：$durStr\n"))
            if (node.resolution.isNotEmpty()) append(tr("分辨率：${node.resolution}\n", "Resolution: ${node.resolution}\n", "解析度：${node.resolution}\n"))
            append(tr("创建时间：$dateStr\n", "Created: $dateStr\n", "建立時間：$dateStr\n"))
            val tagText = if (tags.isEmpty()) tr("无", "None", "無") else tags.joinToString(tr("、", ", ", "、")) { "#$it" }
            append(tr("自定义标签：$tagText", "Tags: $tagText", "自訂標籤：$tagText"))
        }

        MaterialAlertDialogBuilder(ctx)
            .setTitle(getString(R.string.library_details_title))
            .setMessage(detail)
            .setPositiveButton(getString(R.string.library_copy_path)) { _, _ ->
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("media_path", localPath))
                toast(tr("已复制本地路径", "Path copied", "已複製本機路徑"))
            }
            .setNegativeButton(getString(R.string.common_close), null)
            .show()
    }

    private fun showManageTagsDialog(node: VideoNode) {
        val ctx = requireContext()
        val currentTags = VideoTreeStore.getNodeTags(ctx, node).toMutableSet()
        val allCandidates = (VideoMetaStore.presetTags(ctx) + currentTags).distinct()
        val checked = BooleanArray(allCandidates.size) { allCandidates[it] in currentTags }

        MaterialAlertDialogBuilder(ctx)
            .setTitle(tr("标签", "Tags", "標籤"))
            .setMultiChoiceItems(allCandidates.map { "#$it" }.toTypedArray(), checked) { _, which, isChecked ->
                if (isChecked) currentTags.add(allCandidates[which]) else currentTags.remove(allCandidates[which])
            }
            .setPositiveButton(tr("保存", "Save", "儲存")) { _, _ ->
                VideoTreeStore.setNodeTags(ctx, node, currentTags)
                loadVideos()
                toast(tr("已保存", "Saved", "已儲存"))
            }
            .setNeutralButton(tr("+ 自定义", "+ Custom", "+ 自訂")) { _, _ ->
                showAddCustomTagDialog(listOf(node))
            }
            .setNegativeButton(tr("取消", "Cancel", "取消"), null)
            .show()
    }

    private fun showAddCustomTagDialog(nodes: List<VideoNode>) {
        val input = EditText(requireContext()).apply {
            hint = tr("例如：项目需求 / 重要证据 / 家人", "e.g., Project / Evidence / Family", "例如：專案需求 / 重要證據 / 家人")
            isSingleLine = true
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(tr("添加自定义标签", "Add Custom Tag", "新增自訂標籤"))
            .setView(input)
            .setPositiveButton(tr("添加", "Add", "新增")) { _, _ ->
                val tag = input.text.toString().trim().removePrefix("#")
                if (tag.isNotEmpty()) {
                    nodes.forEach { VideoTreeStore.addTagToNode(requireContext(), it, tag) }
                    loadVideos()
                    toast(tr("已添加标签 #$tag", "Added tag #$tag", "已新增標籤 #$tag"))
                }
            }
            .setNegativeButton(tr("取消", "Cancel", "取消"), null)
            .show()
    }

    private fun showBatchTagDialog() {
        val selected = adapter.getSelectedGroups()
        if (selected.isEmpty()) {
            toast(tr("请先勾选至少一个录像组", "Select at least one group first", "請先勾選至少一個錄影組"))
            return
        }
        val candidates = VideoMetaStore.presetTags(requireContext())
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(tr("为已选 ${selected.size} 个录像组批量打标签", "Tag ${selected.size} selected group(s)", "為已選 ${selected.size} 個錄影組批次加標籤"))
            .setItems(candidates.map { "#$it" }.toTypedArray() + tr("+ 自定义新标签…", "+ New custom tag…", "+ 自訂新標籤…")) { _, which ->
                val rootNodes = selected.map { it.rootNode }
                if (which < candidates.size) {
                    val tag = candidates[which]
                    rootNodes.forEach { VideoTreeStore.addTagToNode(requireContext(), it, tag) }
                    setMultiSelect(false)
                    loadVideos()
                    toast(tr("已批量添加 #$tag", "Added #$tag to selected", "已批次新增 #$tag"))
                } else {
                    showAddCustomTagDialog(rootNodes)
                    setMultiSelect(false)
                }
            }
            .setNegativeButton(tr("取消", "Cancel", "取消"), null)
            .show()
    }

    private fun batchShareSelected() {
        val selected = adapter.getSelectedGroups()
        val uris = ArrayList(selected.flatMap { it.flatNodes }.mapNotNull { it.parsedUri() })
        if (uris.isEmpty()) {
            toast(tr("所选录像组中没有可分享的有效文件", "No valid files to share in selection", "所選錄影組中沒有可分享的有效檔案"))
            return
        }
        try {
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, tr("批量分享 ${uris.size} 个文件", "Share ${uris.size} file(s)", "批次分享 ${uris.size} 個檔案")))
        } catch (_: Throwable) {
            toast(tr("分享失败", "Share failed", "分享失敗"))
        }
    }

    private fun confirmBatchDelete() {
        val selected = adapter.getSelectedGroups()
        if (selected.isEmpty()) {
            toast(tr("请先勾选至少一个录像组", "Select at least one group first", "請先勾選至少一個錄影組"))
            return
        }
        val totalFiles = selected.sumOf { it.liveFileCount }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(tr("批量删除 ${selected.size} 个录像组", "Delete ${selected.size} group(s)", "批次刪除 ${selected.size} 個錄影組"))
            .setMessage(
                tr(
                    "将删除所选 ${selected.size} 个录像组内的全部 $totalFiles 个文件及衍生树节点，不可恢复，确定继续吗？",
                    "Permanently delete all $totalFiles file(s) and tree nodes in ${selected.size} selected group(s)? This cannot be undone.",
                    "將刪除所選 ${selected.size} 個錄影組內的全部 $totalFiles 個檔案及衍生樹節點，無法復原，確定繼續嗎？"
                )
            )
            .setPositiveButton(tr("确认删除", "Delete", "確認刪除")) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val ctx = requireContext().applicationContext
                    for (g in selected) {
                        // Delete deepest leaves first so every node cleanly removes!
                        for (entry in g.treeEntries.sortedByDescending { it.depth }) {
                            VideoTreeStore.deleteNodeMedia(ctx, entry.node.nodeId)
                        }
                    }
                    withContext(Dispatchers.Main) {
                        setMultiSelect(false)
                        loadVideos()
                        toast(tr("已删除所选录像组", "Selected groups deleted", "已刪除所選錄影組"))
                    }
                }
            }
            .setNegativeButton(tr("取消", "Cancel", "取消"), null)
            .show()
    }

    private fun playNode(node: VideoNode) {
        val uri = node.parsedUri() ?: return
        val mime = if (node.isAudio) "audio/mp4" else "video/mp4"
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Throwable) {
            toast(tr("未找到可播放此文件的播放器", "No app found to play this file", "找不到可播放此檔案的播放器"))
        }
    }

    private fun shareNode(node: VideoNode) {
        val uri = node.parsedUri() ?: return
        val mime = if (node.isAudio) "audio/mp4" else "video/mp4"
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, tr("分享文件", "Share File", "分享檔案")))
        } catch (_: Throwable) {
            toast(tr("分享失败", "Share failed", "分享失敗"))
        }
    }

    private fun promptRenameNode(node: VideoNode) {
        val uri = node.parsedUri() ?: return
        val input = EditText(requireContext()).apply {
            setText(node.displayName.substringBeforeLast('.'))
            setSelection(text.length)
            isSingleLine = true
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.library_rename_title))
            .setView(input)
            .setPositiveButton(getString(R.string.common_save)) { _, _ ->
                val newBase = input.text.toString().trim()
                if (newBase.isEmpty()) return@setPositiveButton
                val ext = if (node.isAudio) ".m4a" else ".mp4"
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val ok = GallerySaver.renameMedia(requireContext().applicationContext, uri, newBase, node.isAudio)
                    if (ok) {
                        VideoTreeStore.updateNodeDisplayName(requireContext().applicationContext, node.nodeId, "$newBase$ext")
                    }
                    withContext(Dispatchers.Main) {
                        toast(if (ok) tr("重命名成功", "Renamed", "重新命名成功") else tr("重命名失败", "Rename failed", "重新命名失敗"))
                        loadVideos()
                    }
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun promptDeleteNode(node: VideoNode, childCount: Int) {
        val msg = if (childCount > 0) {
            tr(
                "确定删除「${node.displayName}」的原文件？下方还有 $childCount 个衍生版本，将保留空节点维持树结构。",
                "Delete original file \"${node.displayName}\"? $childCount derived version(s) remain below; an empty node will be kept.",
                "確定刪除「${node.displayName}」的原檔案？下方還有 $childCount 個衍生版本，將保留空節點維持樹結構。"
            )
        } else {
            tr(
                "确定删除「${node.displayName}」？删除后无法恢复。",
                "Delete \"${node.displayName}\"? This cannot be undone.",
                "確定刪除「${node.displayName}」？刪除後無法復原。"
            )
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (childCount > 0) tr("删除原文件", "Delete Original", "刪除原檔案") else tr("确认删除", "Confirm Delete", "確認刪除"))
            .setMessage(msg)
            .setPositiveButton(tr("删除", "Delete", "刪除")) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val appCtx = requireContext().applicationContext
                    val outcome = VideoTreeStore.deleteNodeMedia(appCtx, node.nodeId)
                    if (outcome == DeleteNodeOutcome.FAILED) {
                        val uri = node.parsedUri()
                        if (uri != null) {
                            val (deletedDirect, sender) = GallerySaver.tryDeleteOrRequestConsent(appCtx, uri)
                            if (deletedDirect) {
                                VideoTreeStore.deleteNodeMedia(appCtx, node.nodeId)
                                withContext(Dispatchers.Main) {
                                    toast(tr("已删除", "Deleted", "已刪除"))
                                    loadVideos()
                                }
                                return@launch
                            } else if (sender != null) {
                                withContext(Dispatchers.Main) {
                                    pendingDeleteConsentNodeId = node.nodeId
                                    deleteConsentLauncher.launch(
                                        androidx.activity.result.IntentSenderRequest.Builder(sender).build()
                                    )
                                }
                                return@launch
                            }
                        }
                    }
                    withContext(Dispatchers.Main) {
                        when (outcome) {
                            DeleteNodeOutcome.CONVERTED_TO_EMPTY_NODE -> toast(tr("已删除原文件", "Original deleted", "已刪除原檔案"))
                            DeleteNodeOutcome.REMOVED_COMPLETELY -> toast(tr("已删除", "Deleted", "已刪除"))
                            else -> toast(tr("删除失败", "Delete failed", "刪除失敗"))
                        }
                        loadVideos()
                    }
                }
            }
            .setNegativeButton(tr("取消", "Cancel", "取消"), null)
            .show()
    }

    private fun confirmPurgeEmptyNode(node: VideoNode) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(tr("彻底删除空节点", "Remove Empty Node", "徹底刪除空節點"))
            .setMessage(
                tr(
                    "空节点「${node.displayName}」下已无任何子节点，确定将其从录像组中彻底移除吗？",
                    "Empty node \"${node.displayName}\" has no child nodes left. Remove it permanently?",
                    "空節點「${node.displayName}」下已無任何子節點，確定將其從錄影組中徹底移除嗎？"
                )
            )
            .setPositiveButton(tr("彻底删除", "Remove", "徹底刪除")) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val outcome = VideoTreeStore.purgeEmptyNodeIfLeaf(requireContext().applicationContext, node.nodeId)
                    withContext(Dispatchers.Main) {
                        when (outcome) {
                            DeleteNodeOutcome.REMOVED_COMPLETELY -> toast(tr("已彻底移除空节点", "Empty node removed", "已徹底移除空節點"))
                            DeleteNodeOutcome.BLOCKED_HAS_CHILDREN -> toast(tr("该空节点下仍有子节点，请先清空子节点", "Cannot remove: child nodes still exist", "此空節點下仍有子節點，請先清空子節點"))
                            else -> toast(tr("移除失败", "Remove failed", "移除失敗"))
                        }
                        loadVideos()
                    }
                }
            }
            .setNegativeButton(tr("取消", "Cancel", "取消"), null)
            .show()
    }

    private fun showRawVideosDialog() {
        val rawFiles = GallerySaver.listRawVideos(requireContext())
        if (rawFiles.isEmpty()) return
        val labels = rawFiles.map { f ->
            "${f.name} (${"%.1f".format(f.length() / (1024.0 * 1024.0))} MB)"
        }.toTypedArray()

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(tr("选择未合成无声原片", "Unmerged Silent Videos", "選擇未合成無聲原片"))
            .setItems(labels) { _, which -> showRawFileActionDialog(rawFiles[which]) }
            .setNegativeButton(tr("关闭", "Close", "關閉"), null)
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
            .setItems(
                arrayOf(
                    tr("🎵 选系统录音合成", "🎵 Merge with Call Recording", "🎵 選系統錄音合成"),
                    tr("📂 选本地音频合成", "📂 Merge with Local Audio", "📂 選本機音訊合成"),
                    tr("🗑️ 删除", "🗑️ Delete", "🗑️ 刪除")
                )
            ) { _, which ->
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
                        toast(tr("已删除原片", "Raw video deleted", "已刪除原片"))
                    }
                }
            }
            .setNegativeButton(tr("取消", "Cancel", "取消"), null)
            .show()
    }

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }
}
