package com.callrecorder.screen.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.callrecorder.screen.R
import com.callrecorder.screen.databinding.ItemDateHeaderBinding
import com.callrecorder.screen.databinding.ItemVideoCardBinding
import com.callrecorder.screen.i18n.tr
import com.callrecorder.screen.recorder.NodeOpType
import com.callrecorder.screen.recorder.VideoGroup
import com.callrecorder.screen.recorder.VideoNode
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class LibraryListRow {
    data class DateHeader(val label: String, val groupCount: Int, val totalMb: Double) : LibraryListRow()
    data class GroupRow(val group: VideoGroup) : LibraryListRow()
}

class VideoLibraryAdapter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onPlayNode: (VideoNode) -> Unit,
    private val onCompressNode: (VideoNode) -> Unit,
    private val onTrimNode: (VideoNode) -> Unit,
    private val onMosaicNode: (VideoNode) -> Unit,
    private val onOpenNodeMenu: (VideoGroup, VideoNode, Int) -> Unit,
    private val onPurgeEmptyNode: (VideoNode) -> Unit,
    private val onOpenTreeCanvas: (VideoGroup) -> Unit,
    private val onDeepTreeViewing: (VideoGroup) -> Unit,
    private val onSelectionChanged: (Int) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_DATE_HEADER = 0
        private const val TYPE_VIDEO_GROUP = 1
    }

    private var rows: List<LibraryListRow> = emptyList()
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
    private val thumbCache = object : LruCache<Long, Bitmap>(32) {}

    var isMultiSelectMode: Boolean = false
        private set

    /** Per-group expansion state (keyed by rootNode.nodeId) and tree-vs-list display toggle. */
    private val selectedGroupRootIds = LinkedHashSet<String>()
    private var expandedGroupRootId: String? = null
    private var showTreeStructure: Boolean = true

    fun submitRows(newRows: List<LibraryListRow>) {
        val oldRows = rows
        val validRootIds = newRows.mapNotNull { (it as? LibraryListRow.GroupRow)?.group?.rootNode?.nodeId }.toSet()
        selectedGroupRootIds.retainAll(validRootIds)
        if (expandedGroupRootId != null && expandedGroupRootId !in validRootIds) {
            expandedGroupRootId = null
        }
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldRows.size
            override fun getNewListSize(): Int = newRows.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                val o = oldRows[oldPos]
                val n = newRows[newPos]
                return when {
                    o is LibraryListRow.DateHeader && n is LibraryListRow.DateHeader -> o.label == n.label
                    o is LibraryListRow.GroupRow && n is LibraryListRow.GroupRow ->
                        o.group.rootNode.nodeId == n.group.rootNode.nodeId
                    else -> false
                }
            }
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                oldRows[oldPos] == newRows[newPos]
        })
        rows = newRows
        diff.dispatchUpdatesTo(this)
        onSelectionChanged(selectedGroupRootIds.size)
    }

    fun getGroupAt(position: Int): VideoGroup? = (rows.getOrNull(position) as? LibraryListRow.GroupRow)?.group

    fun isGroupRow(position: Int): Boolean = rows.getOrNull(position) is LibraryListRow.GroupRow

    fun setMultiSelectMode(enabled: Boolean, initialRootId: String? = null) {
        isMultiSelectMode = enabled
        selectedGroupRootIds.clear()
        if (enabled) {
            expandedGroupRootId = null
            if (initialRootId != null) selectedGroupRootIds.add(initialRootId)
        }
        notifyDataSetChanged()
        onSelectionChanged(selectedGroupRootIds.size)
    }

    fun toggleSelectAll() {
        val allRootIds = rows.mapNotNull { (it as? LibraryListRow.GroupRow)?.group?.rootNode?.nodeId }
        if (selectedGroupRootIds.size == allRootIds.size) {
            selectedGroupRootIds.clear()
        } else {
            selectedGroupRootIds.clear()
            selectedGroupRootIds.addAll(allRootIds)
        }
        notifyDataSetChanged()
        onSelectionChanged(selectedGroupRootIds.size)
    }

    fun getSelectedGroups(): List<VideoGroup> {
        return rows.mapNotNull { (it as? LibraryListRow.GroupRow)?.group }
            .filter { it.rootNode.nodeId in selectedGroupRootIds }
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is LibraryListRow.DateHeader -> TYPE_DATE_HEADER
        is LibraryListRow.GroupRow -> TYPE_VIDEO_GROUP
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_DATE_HEADER) {
            DateHeaderVH(ItemDateHeaderBinding.inflate(inflater, parent, false))
        } else {
            GroupVH(ItemVideoCardBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is LibraryListRow.DateHeader -> (holder as DateHeaderVH).bind(row)
            is LibraryListRow.GroupRow -> (holder as GroupVH).bind(row.group)
        }
    }

    override fun getItemCount(): Int = rows.size

    inner class DateHeaderVH(private val b: ItemDateHeaderBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(row: LibraryListRow.DateHeader) {
            b.tvDateHeaderTitle.text = row.label
            val enCount = if (row.groupCount == 1) "1 group" else "${row.groupCount} groups"
            b.tvDateHeaderMeta.text = context.tr(
                "${row.groupCount} 组 · %.1f MB",
                "$enCount · %.1f MB",
                "${row.groupCount} 組 · %.1f MB"
            ).format(row.totalMb)
        }
    }

    inner class GroupVH(private val b: ItemVideoCardBinding) : RecyclerView.ViewHolder(b.root) {

        private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

        fun bind(group: VideoGroup) {
            val root = group.rootNode
            val isMultiNodeGroup = group.totalNodeCount > 1 || root.isEmptyNode
            val isExpanded = !isMultiSelectMode && (expandedGroupRootId == root.nodeId)

            b.tvVideoTitle.text = if (root.isEmptyNode) {
                context.tr("[空根节点] ${root.displayName}", "[Empty Root] ${root.displayName}", "[空根節點] ${root.displayName}")
            } else {
                root.displayName
            }
            b.tvVideoTitle.alpha = if (root.isEmptyNode) 0.72f else 1.0f

            val sizeMb = group.totalLiveSizeBytes / (1024.0 * 1024.0)
            val dateStr = dateFmt.format(Date(group.sortTimestampSec * 1000L))
            val resHint = root.resolution.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""
            b.tvVideoMeta.text = "$dateStr · %.1f MB$resHint".format(sizeMb)

            val sec = (group.maxDurationMs / 1000L).coerceAtLeast(0L)
            b.tvDurationBadge.text = if (root.isAudio && group.totalNodeCount == 1) {
                "M4A ${String.format("%02d:%02d", sec / 60, sec % 60)}"
            } else {
                String.format("%02d:%02d", sec / 60, sec % 60)
            }
            b.tvPinnedBadge.visibility = if (group.isPinned) View.VISIBLE else View.GONE

            // Derivative group badge (NO technical Plan A / Shizuku labels!)
            if (isMultiNodeGroup) {
                val ops = group.flatNodes.drop(1).map { it.opType.localizedLabel(context) }.distinct().joinToString("/")
                val badgeText = when {
                    root.isEmptyNode && group.totalNodeCount == 1 -> context.tr("⬜ 空节点 · 可移除", "⬜ Empty · Removable", "⬜ 空節點 · 可移除")
                    root.isEmptyNode -> context.tr(
                        "🌳 ${group.totalNodeCount} 个版本 · 原片已删",
                        "🌳 ${group.totalNodeCount} versions · Original deleted",
                        "🌳 ${group.totalNodeCount} 個版本 · 原片已刪"
                    )
                    else -> context.tr(
                        "🌳 ${group.totalNodeCount} 个版本 · $ops",
                        "🌳 ${group.totalNodeCount} versions · $ops",
                        "🌳 ${group.totalNodeCount} 個版本 · $ops"
                    )
                }
                b.tvGroupBadge.text = badgeText
                b.tvGroupBadge.setTextColor(if (root.isEmptyNode) Color.parseColor("#B45309") else Color.parseColor("#2563EB"))
                b.tvGroupBadge.visibility = View.VISIBLE
            } else if (root.opType != NodeOpType.ORIGINAL) {
                b.tvGroupBadge.text = "${opEmoji(root.opType)} ${root.opType.localizedLabel(context)}${if (root.opDetail.isNotEmpty()) " · ${root.opDetail}" else ""}"
                b.tvGroupBadge.setTextColor(Color.parseColor("#2563EB"))
                b.tvGroupBadge.visibility = View.VISIBLE
            } else {
                b.tvGroupBadge.visibility = View.GONE
            }

            if (group.groupTags.isNotEmpty()) {
                b.tvCustomTags.visibility = View.VISIBLE
                b.tvCustomTags.text = group.groupTags.joinToString("  ") { "#$it" }
            } else {
                b.tvCustomTags.visibility = View.GONE
            }

            // Multi-select & expand chevron
            b.cbSelect.visibility = if (isMultiSelectMode) View.VISIBLE else View.GONE
            b.tvExpandChevron.visibility = if (isMultiSelectMode) View.GONE else View.VISIBLE
            b.tvExpandChevron.text = if (isExpanded) "▴" else "▾"
            b.cbSelect.setOnCheckedChangeListener(null)
            b.cbSelect.isChecked = root.nodeId in selectedGroupRootIds
            b.cbSelect.setOnCheckedChangeListener { _, checked ->
                if (checked) selectedGroupRootIds.add(root.nodeId) else selectedGroupRootIds.remove(root.nodeId)
                onSelectionChanged(selectedGroupRootIds.size)
            }

            // Thumbnail (root video, or first live video child if root is empty)
            val thumbNode = group.thumbVideoNode
            b.ivThumb.tag = thumbNode?.mediaStoreId
            if (thumbNode?.mediaStoreId != null && thumbNode.parsedUri() != null) {
                val msId = thumbNode.mediaStoreId
                val cached = thumbCache.get(msId)
                if (cached != null) {
                    b.ivThumb.setImageBitmap(cached)
                } else {
                    b.ivThumb.setImageDrawable(null)
                    scope.launch(Dispatchers.IO) {
                        val bmp = loadVideoThumbnail(thumbNode)
                        if (bmp != null) {
                            thumbCache.put(msId, bmp)
                            withContext(Dispatchers.Main) {
                                if (b.ivThumb.tag == msId) {
                                    b.ivThumb.setImageBitmap(bmp)
                                }
                            }
                        }
                    }
                }
            } else {
                b.ivThumb.setImageDrawable(null)
            }

            // Expanded panel: single live video -> quick action bar; multi-node or empty -> Tree/List view!
            if (isExpanded && !isMultiNodeGroup) {
                b.layoutCardActions.visibility = View.VISIBLE
                b.layoutGroupTreePanel.visibility = View.GONE
                val isAudio = root.isAudio
                b.btnCompress.visibility = if (isAudio) View.GONE else View.VISIBLE
                b.btnTrim.visibility = if (isAudio) View.GONE else View.VISIBLE
                b.btnMosaic.visibility = if (isAudio) View.GONE else View.VISIBLE
                b.btnPlay.setOnClickListener { onPlayNode(root) }
                b.btnCompress.setOnClickListener { onCompressNode(root) }
                b.btnTrim.setOnClickListener { onTrimNode(root) }
                b.btnMosaic.setOnClickListener { onMosaicNode(root) }
                b.btnMore.setOnClickListener { onOpenNodeMenu(group, root, 0) }
            } else if (isExpanded) {
                b.layoutCardActions.visibility = View.GONE
                b.layoutGroupTreePanel.visibility = View.VISIBLE
                b.tvTreePanelTitle.text = context.tr(
                    "${group.totalNodeCount} 个版本 · ${group.maxDepth + 1} 层",
                    "${group.totalNodeCount} versions · ${group.maxDepth + 1} levels",
                    "${group.totalNodeCount} 個版本 · ${group.maxDepth + 1} 層"
                )
                b.btnOpenTreeCanvas.setOnClickListener { onOpenTreeCanvas(group) }
                b.btnToggleTreeListMode.text = if (showTreeStructure) {
                    context.tr("🌳 树状", "🌳 Tree", "🌳 樹狀")
                } else {
                    context.tr("📋 列表", "📋 List", "📋 清單")
                }
                b.btnToggleTreeListMode.setOnClickListener {
                    showTreeStructure = !showTreeStructure
                    notifyDataSetChanged()
                    if (showTreeStructure && group.maxDepth >= 3) {
                        onDeepTreeViewing(group)
                    }
                }
                renderGroupNodes(group)
            } else {
                b.layoutCardActions.visibility = View.GONE
                b.layoutGroupTreePanel.visibility = View.GONE
            }

            b.root.setOnClickListener {
                if (isMultiSelectMode) {
                    if (root.nodeId in selectedGroupRootIds) selectedGroupRootIds.remove(root.nodeId)
                    else selectedGroupRootIds.add(root.nodeId)
                    b.cbSelect.isChecked = root.nodeId in selectedGroupRootIds
                    onSelectionChanged(selectedGroupRootIds.size)
                } else {
                    val willExpand = expandedGroupRootId != root.nodeId
                    expandedGroupRootId = if (willExpand) root.nodeId else null
                    notifyDataSetChanged()
                    if (willExpand && isMultiNodeGroup && showTreeStructure && group.maxDepth >= 3) {
                        onDeepTreeViewing(group)
                    }
                }
            }
            b.root.setOnLongClickListener {
                if (!isMultiSelectMode) {
                    val rootChildren = group.treeEntries.firstOrNull()?.childCount ?: 0
                    onOpenNodeMenu(group, root, rootChildren)
                }
                true
            }
        }

        private fun renderGroupNodes(group: VideoGroup) {
            b.containerTreeNodes.removeAllViews()
            val entries = group.treeEntries
            for (entry in entries) {
                val node = entry.node
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4), dp(6), dp(2), dp(6))
                    setBackgroundColor(
                        if (node.isEmptyNode) Color.parseColor("#0C000000") else Color.TRANSPARENT
                    )
                }

                // Tree branch prefix in Tree View mode
                if (showTreeStructure && entry.treePrefix.isNotEmpty()) {
                    val tvBranch = TextView(context).apply {
                        text = entry.treePrefix
                        typeface = Typeface.MONOSPACE
                        textSize = 11.5f
                        setTextColor(Color.parseColor("#64748B"))
                    }
                    row.addView(tvBranch)
                }

                val infoCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }

                val badge = if (node.isEmptyNode) {
                    context.tr("⬜ 空节点", "⬜ Empty", "⬜ 空節點")
                } else {
                    "${opEmoji(node.opType)} ${node.opType.localizedLabel(context)}"
                }
                val titleLine = TextView(context).apply {
                    text = "[$badge] ${node.displayName}"
                    textSize = 12.5f
                    paint.isFakeBoldText = !node.isEmptyNode
                    alpha = if (node.isEmptyNode) 0.58f else 0.95f
                    maxLines = 1
                }

                val subText = if (node.isEmptyNode) {
                    if (entry.childCount > 0) {
                        val enKids = if (entry.childCount == 1) "1 child" else "${entry.childCount} children"
                        context.tr(
                            "原文件已删 · ${entry.childCount} 个子版本",
                            "Original deleted · $enKids",
                            "原檔案已刪 · ${entry.childCount} 個子版本"
                        )
                    } else {
                        context.tr("原文件已删 · 可移除", "Original deleted · Removable", "原檔案已刪 · 可移除")
                    }
                } else {
                    val mb = node.sizeBytes / (1024.0 * 1024.0)
                    val detail = node.opDetail.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""
                    val dur = (node.durationMs / 1000L).coerceAtLeast(0L)
                    val durStr = if (dur > 0L) " · ${String.format("%02d:%02d", dur / 60, dur % 60)}" else ""
                    "%.2f MB$durStr$detail".format(mb)
                }
                val subLine = TextView(context).apply {
                    text = subText
                    textSize = 11f
                    alpha = 0.68f
                    maxLines = 1
                }
                infoCol.addView(titleLine)
                infoCol.addView(subLine)
                row.addView(infoCol)

                if (node.isEmptyNode) {
                    if (entry.childCount == 0) {
                        val btnPurge = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                            text = context.tr("移除", "Remove", "移除")
                            textSize = 10.5f
                            setTextColor(Color.parseColor("#DC2626"))
                            minWidth = 0
                            minHeight = 0
                            insetTop = 0
                            insetBottom = 0
                            setPadding(dp(8), 0, dp(8), 0)
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)).apply {
                                marginStart = dp(4)
                            }
                            setOnClickListener { onPurgeEmptyNode(node) }
                        }
                        row.addView(btnPurge)
                    } else {
                        val btnInfo = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                            text = "⋯"
                            textSize = 12f
                            minWidth = 0
                            minHeight = 0
                            insetTop = 0
                            insetBottom = 0
                            setPadding(dp(8), 0, dp(8), 0)
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)).apply {
                                marginStart = dp(4)
                            }
                            setOnClickListener { onOpenNodeMenu(group, node, entry.childCount) }
                        }
                        row.addView(btnInfo)
                    }
                } else {
                    val btnPlaySmall = MaterialButton(context).apply {
                        text = context.tr("播放", "Play", "播放")
                        textSize = 10.5f
                        minWidth = 0
                        minHeight = 0
                        insetTop = 0
                        insetBottom = 0
                        setPadding(dp(8), 0, dp(8), 0)
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)).apply {
                            marginStart = dp(4)
                        }
                        setOnClickListener { onPlayNode(node) }
                    }
                    val btnNodeMore = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        text = context.tr("操作", "More", "操作")
                        textSize = 10.5f
                        minWidth = 0
                        minHeight = 0
                        insetTop = 0
                        insetBottom = 0
                        setPadding(dp(8), 0, dp(8), 0)
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)).apply {
                            marginStart = dp(4)
                        }
                        setOnClickListener { onOpenNodeMenu(group, node, entry.childCount) }
                    }
                    row.addView(btnPlaySmall)
                    row.addView(btnNodeMore)
                }

                row.setOnClickListener {
                    if (!node.isEmptyNode) onPlayNode(node) else onOpenNodeMenu(group, node, entry.childCount)
                }
                row.setOnLongClickListener {
                    onOpenNodeMenu(group, node, entry.childCount)
                    true
                }

                b.containerTreeNodes.addView(row)
            }
        }

        private fun opEmoji(op: NodeOpType): String = when (op) {
            NodeOpType.ORIGINAL -> "🎬"
            NodeOpType.COMPRESS -> "🗜️"
            NodeOpType.TRIM -> "✂️"
            NodeOpType.MOSAIC -> "🔲"
            NodeOpType.AUDIO -> "🔊"
        }

        private fun loadVideoThumbnail(node: VideoNode): Bitmap? {
            val u = node.parsedUri() ?: return null
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(u, Size(240, 170), null)
                } else null
            } catch (_: Throwable) {
                null
            }
        }
    }
}
