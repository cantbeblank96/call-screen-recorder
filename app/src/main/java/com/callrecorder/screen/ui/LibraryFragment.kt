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

    private enum class SortMode(val label: String) {
        NEWEST("最新优先"),
        LARGEST("体积最大优先"),
        LONGEST("时长最长优先")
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
            toast("已通过系统授权删除文件")
            loadVideos()
        } else if (nodeId != null) {
            toast("未获得系统删除授权")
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
            binding.btnToggleDateGroup.text = if (groupByDate) "📅 按日期分组：开" else "📅 按日期分组：关"
            applyFilterAndBuildRows()
        }

        // Sort mode picker
        binding.btnSortMode.setOnClickListener {
            val modes = SortMode.entries
            val cur = modes.indexOf(sortMode).coerceAtLeast(0)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("选择排序方式")
                .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), cur) { d, which ->
                    sortMode = modes[which]
                    binding.btnSortMode.text = "⇅ 排序：${sortMode.label}"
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
            toast("正在取消后台任务…")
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
                    val qText = if (st.queuedCount > 0) " · 排队 +${st.queuedCount}" else ""
                    binding.tvBgProcessTitle.text = "⚙️ 后台处理中：${st.activeTitle} (${st.progress}%)$qText"
                    binding.tvBgProcessFile.text = st.activeFileName
                    binding.pbBgProcess.progress = st.progress
                } else {
                    binding.cardBgProcess.visibility = View.GONE
                }

                val done = st.lastCompleted
                if (done != null && done.eventId != lastHandledProcessEventId) {
                    lastHandledProcessEventId = done.eventId
                    loadVideos()
                    toast(if (done.ok) "✅ ${done.title}（已挂载到录像组）" else done.summary)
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
                    val label = if (group.isPinned) "取消置顶" else "置顶录像组"
                    c.drawText(label, itemView.left + 24f * resources.displayMetrics.density, itemView.top + itemView.height / 2f + 10f, textPaint)
                } else if (dX < -12f && group != null) {
                    val rect = RectF(itemView.right + dX, itemView.top.toFloat(), itemView.right.toFloat(), itemView.bottom.toFloat())
                    c.drawRoundRect(rect, radius, radius, leftPaint)
                    val label = "压缩 / 剪辑 / 打码 / 更多"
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
                    toast(if (nowPinned) "已置顶：${group.rootNode.displayName}" else "已取消置顶")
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
                binding.tvLibrarySummary.text = "共 %d 组 · %d 个有效文件 · 占用 %.1f MB".format(
                    groups.size, totalLiveFiles, totalMb
                )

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
                it.opType.badgeLabel.contains(q) || it.opDetail.lowercase(Locale.getDefault()).contains(q)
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
                val bucketLabel = if (g.isPinned) "📌 已置顶" else computeDateBucketLabel(g.sortTimestampSec)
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
            "未找到与“$searchQuery”匹配的录像或标签"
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
            sameYear && dayDiff == 0 -> "今天"
            sameYear && dayDiff == 1 -> "昨天"
            sameYear && dayDiff in 2..6 -> "最近 7 天"
            else -> SimpleDateFormat("yyyy 年 MM 月", Locale.CHINA).format(Date(epochSec * 1000L))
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
            text = if (node.isEmptyNode) "⬜ [空节点] ${node.displayName}" else node.displayName
            textSize = 15f
            paint.isFakeBoldText = true
            setPadding(0, 0, 0, dp(10))
        }
        container.addView(header)

        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (group.totalNodeCount > 1) {
            actions.add("🗺️ 全屏画板看树（共 ${group.totalNodeCount} 节点 · ${group.maxDepth + 1} 层）" to {
                openTreeCanvas(group)
            })
        }
        if (node.isEmptyNode) {
            if (childCount > 0) {
                actions.add("ℹ️ 空节点说明（含 $childCount 个子节点，需先清空子节点才能彻底删除）" to {
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle("⬜ 空节点保护机制")
                        .setMessage("该节点对应的媒体文件已被删除，但由于其下方仍挂载着 $childCount 个衍生子节点（如压缩/剪辑/打码版本），系统自动保留此空节点以维持录像组树状关系。\n\n当所有子节点均被删除后，即可彻底删除此空节点。")
                        .setPositiveButton("知道了", null)
                        .show()
                })
            } else {
                actions.add("🗑️ 彻底删除此空节点" to { confirmPurgeEmptyNode(node) })
            }
            if (node.nodeId == group.rootNode.nodeId) {
                actions.add((if (group.isPinned) "📌 取消置顶该录像组" else "📌 置顶该录像组") to {
                    VideoTreeStore.toggleGroupPin(ctx, group.rootNode)
                    loadVideos()
                })
            }
            actions.add("🏷️ 管理节点标签（查看 / 打标）" to { showManageTagsDialog(node) })
        } else {
            actions.add("▶️ 播放文件" to { playNode(node) })
            if (!node.isAudio) {
                actions.add("🗜️ 压缩 / 转换格式（后台运行 · 支持提取音频）" to { showCompressConvertDialog(node) })
                actions.add("✂️ 剪辑视频（裁剪起止时间）" to { openTrimDialog(node) })
                actions.add("🔲 区域打码（隐私脱敏编辑器）" to { openMosaicEditor(node) })
            }
            if (node.nodeId == group.rootNode.nodeId) {
                actions.add((if (group.isPinned) "📌 取消置顶该录像组" else "📌 置顶该录像组") to {
                    val nowPinned = VideoTreeStore.toggleGroupPin(ctx, group.rootNode)
                    toast(if (nowPinned) "已置顶该录像组" else "已取消置顶")
                    loadVideos()
                })
            }
            actions.add("🏷️ 管理标签（查看 / 打标）" to { showManageTagsDialog(node) })
            actions.add("ℹ️ 查看本地路径与详细信息" to { showNodeDetailsDialog(group, node, childCount) })
            actions.add("✏️ 重命名文件" to { promptRenameNode(node) })
            actions.add("📤 分享文件" to { shareNode(node) })
            actions.add("☑️ 进入录像组多选模式" to { setMultiSelect(true, group.rootNode.nodeId) })
            val delLabel = if (childCount > 0) {
                "🗑️ 删除文件（保留为树中空节点）"
            } else {
                "🗑️ 删除文件"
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
            text = "源文件：${node.displayName}\n当前大小：%.1f MB · 时长 %02d:%02d · 手机剩余 %.1f GB\n处理将在后台运行，完成后自动挂载为当前节点的子节点。".format(
                origMb, durSec / 60, durSec % 60, freeGb
            )
            textSize = 12.5f
            alpha = 0.82f
            setPadding(0, 0, 0, dp(10))
        }
        root.addView(infoTv)

        val radioGroup = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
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
            selectedIdx = (group.findViewById<RadioButton>(checkedId)?.tag as? Int) ?: 0
        }
        root.addView(radioGroup)

        val cbDeleteOrig = CheckBox(ctx).apply {
            text = "转换成功后删除原大文件（原节点将保留为空节点）"
            textSize = 12.5f
            isChecked = false
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(cbDeleteOrig)

        MaterialAlertDialogBuilder(ctx)
            .setTitle("🗜️ 后台视频压缩与格式转换")
            .setView(root)
            .setPositiveButton("提交后台处理") { _, _ ->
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
                toast("已加入后台队列，可自由使用软件（进度见顶部与通知栏）")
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
            .setTitle("🗺️ 当前衍生树较深（共 ${group.maxDepth + 1} 层）")
            .setMessage(
                "该录像组已有 ${group.totalNodeCount} 个节点、最大深度达 ${group.maxDepth + 1} 层，在普通列表卡片内按树状缩进显示会较为拥挤。\n\n是否切换到「全屏画板看树」模式？可在画板上自由拖动、双指放大缩小，并直接点击任意节点操作。"
            )
            .setPositiveButton("进入全屏看树") { _, _ ->
                openTreeCanvas(group)
            }
            .setNegativeButton("留在卡片内查看", null)
            .show()
    }

    private fun openMosaicEditor(node: VideoNode) {
        if (node.isEmptyNode || node.isAudio) {
            toast("仅支持对有效视频进行区域打码")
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
            append("文件名：${node.displayName}\n")
            append("节点类型：${node.opType.badgeLabel}${if (node.opDetail.isNotEmpty()) "（${node.opDetail}）" else ""}\n")
            append("直接子节点数：$childCount 个 · 所属录像组共 ${group.totalNodeCount} 个节点\n")
            append("本地路径：$localPath\n")
            append("文件大小：%.2f MB\n".format(sizeMb))
            append("媒体时长：${String.format("%02d:%02d", durSec / 60, durSec % 60)}\n")
            if (node.resolution.isNotEmpty()) append("分辨率：${node.resolution}\n")
            append("创建时间：$dateStr\n")
            append("自定义标签：${if (tags.isEmpty()) "无" else tags.joinToString("、") { "#$it" }}")
        }

        MaterialAlertDialogBuilder(ctx)
            .setTitle(getString(R.string.library_details_title))
            .setMessage(detail)
            .setPositiveButton(getString(R.string.library_copy_path)) { _, _ ->
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("media_path", localPath))
                toast("已复制本地路径")
            }
            .setNegativeButton(getString(R.string.common_close), null)
            .show()
    }

    private fun showManageTagsDialog(node: VideoNode) {
        val ctx = requireContext()
        val currentTags = VideoTreeStore.getNodeTags(ctx, node).toMutableSet()
        val allCandidates = (VideoMetaStore.PRESET_TAGS + currentTags).distinct()
        val checked = BooleanArray(allCandidates.size) { allCandidates[it] in currentTags }

        MaterialAlertDialogBuilder(ctx)
            .setTitle("🏷️ 管理标签：${node.displayName}")
            .setMultiChoiceItems(allCandidates.map { "#$it" }.toTypedArray(), checked) { _, which, isChecked ->
                if (isChecked) currentTags.add(allCandidates[which]) else currentTags.remove(allCandidates[which])
            }
            .setPositiveButton("保存标签") { _, _ ->
                VideoTreeStore.setNodeTags(ctx, node, currentTags)
                loadVideos()
                toast("标签已更新")
            }
            .setNeutralButton("+ 新增自定义标签") { _, _ ->
                showAddCustomTagDialog(listOf(node))
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAddCustomTagDialog(nodes: List<VideoNode>) {
        val input = EditText(requireContext()).apply {
            hint = "例如：项目需求 / 重要证据 / 家人"
            isSingleLine = true
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("添加自定义标签")
            .setView(input)
            .setPositiveButton("添加") { _, _ ->
                val tag = input.text.toString().trim().removePrefix("#")
                if (tag.isNotEmpty()) {
                    nodes.forEach { VideoTreeStore.addTagToNode(requireContext(), it, tag) }
                    loadVideos()
                    toast("已添加标签 #$tag")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showBatchTagDialog() {
        val selected = adapter.getSelectedGroups()
        if (selected.isEmpty()) {
            toast("请先勾选至少一个录像组")
            return
        }
        val candidates = VideoMetaStore.PRESET_TAGS
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("为已选 ${selected.size} 个录像组批量打标签")
            .setItems(candidates.map { "#$it" }.toTypedArray() + "+ 自定义新标签…") { _, which ->
                val rootNodes = selected.map { it.rootNode }
                if (which < candidates.size) {
                    val tag = candidates[which]
                    rootNodes.forEach { VideoTreeStore.addTagToNode(requireContext(), it, tag) }
                    setMultiSelect(false)
                    loadVideos()
                    toast("已批量添加 #$tag")
                } else {
                    showAddCustomTagDialog(rootNodes)
                    setMultiSelect(false)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun batchShareSelected() {
        val selected = adapter.getSelectedGroups()
        val uris = ArrayList(selected.flatMap { it.flatNodes }.mapNotNull { it.parsedUri() })
        if (uris.isEmpty()) {
            toast("所选录像组中没有可分享的有效文件")
            return
        }
        try {
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "批量分享 ${uris.size} 个文件"))
        } catch (_: Throwable) {
            toast("分享失败")
        }
    }

    private fun confirmBatchDelete() {
        val selected = adapter.getSelectedGroups()
        if (selected.isEmpty()) {
            toast("请先勾选至少一个录像组")
            return
        }
        val totalFiles = selected.sumOf { it.liveFileCount }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("批量删除 ${selected.size} 个录像组")
            .setMessage("将删除所选 ${selected.size} 个录像组内的全部 $totalFiles 个文件及衍生树节点，不可恢复，确定继续吗？")
            .setPositiveButton("确认删除") { _, _ ->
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
                        toast("已删除所选录像组")
                    }
                }
            }
            .setNegativeButton("取消", null)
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
            toast("未找到可播放此文件的播放器")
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
            startActivity(Intent.createChooser(intent, "分享文件"))
        } catch (_: Throwable) {
            toast("分享失败")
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
                        toast(if (ok) "重命名成功" else "重命名失败")
                        loadVideos()
                    }
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun promptDeleteNode(node: VideoNode, childCount: Int) {
        val msg = if (childCount > 0) {
            "确定要删除「${node.displayName}」的媒体文件吗？\n\n注意：该节点下仍有 $childCount 个衍生子节点，删除后此节点将保留为空节点以维系录像组树结构（待所有子节点删除后才可彻底删除空节点）。"
        } else {
            "确定要彻底删除「${node.displayName}」吗？删除后无法恢复。"
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (childCount > 0) "删除节点文件（保留空节点）" else "确认删除")
            .setMessage(msg)
            .setPositiveButton("删除") { _, _ ->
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
                                    toast("已删除")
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
                            DeleteNodeOutcome.CONVERTED_TO_EMPTY_NODE -> toast("已删除原文件，该节点已保留为树中空节点")
                            DeleteNodeOutcome.REMOVED_COMPLETELY -> toast("已彻底删除")
                            else -> toast("删除失败（可能无写入权限）")
                        }
                        loadVideos()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmPurgeEmptyNode(node: VideoNode) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("彻底删除空节点")
            .setMessage("空节点「${node.displayName}」下已无任何子节点，确定将其从录像组中彻底移除吗？")
            .setPositiveButton("彻底删除") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val outcome = VideoTreeStore.purgeEmptyNodeIfLeaf(requireContext().applicationContext, node.nodeId)
                    withContext(Dispatchers.Main) {
                        when (outcome) {
                            DeleteNodeOutcome.REMOVED_COMPLETELY -> toast("已彻底移除空节点")
                            DeleteNodeOutcome.BLOCKED_HAS_CHILDREN -> toast("该空节点下仍有子节点，请先清空子节点")
                            else -> toast("移除失败")
                        }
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
            .setTitle("选择未合成无声原片")
            .setItems(labels) { _, which -> showRawFileActionDialog(rawFiles[which]) }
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
            .setItems(arrayOf("🎵 挑选系统通话录音合成", "📂 手动选择音频文件合成", "🗑️ 删除该无声原片")) { _, which ->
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

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }
}
