package com.callrecorder.screen.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.callrecorder.screen.R
import com.callrecorder.screen.databinding.ItemVideoCardBinding
import com.callrecorder.screen.recorder.SavedVideoItem
import com.callrecorder.screen.recorder.VideoMetaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class VideoLibraryAdapter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onPlay: (SavedVideoItem) -> Unit,
    private val onShare: (SavedVideoItem) -> Unit,
    private val onManageTags: (SavedVideoItem) -> Unit,
    private val onOpenMenu: (SavedVideoItem) -> Unit,
    private val onSelectionChanged: (Int) -> Unit
) : RecyclerView.Adapter<VideoLibraryAdapter.VideoViewHolder>() {

    private var items: List<SavedVideoItem> = emptyList()
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
    private val thumbCache = object : LruCache<Long, Bitmap>(28) {}

    var isMultiSelectMode: Boolean = false
        private set

    private val selectedIds = LinkedHashSet<Long>()
    private var expandedVideoId: Long? = null

    fun submitList(newItems: List<SavedVideoItem>) {
        items = newItems
        val validIds = newItems.map { it.id }.toSet()
        selectedIds.retainAll(validIds)
        if (expandedVideoId != null && expandedVideoId !in validIds) {
            expandedVideoId = null
        }
        notifyDataSetChanged()
        onSelectionChanged(selectedIds.size)
    }

    fun getItemAt(position: Int): SavedVideoItem? = items.getOrNull(position)

    fun setMultiSelectMode(enabled: Boolean, initialSelectedId: Long? = null) {
        isMultiSelectMode = enabled
        selectedIds.clear()
        if (enabled) {
            expandedVideoId = null
            if (initialSelectedId != null) {
                selectedIds.add(initialSelectedId)
            }
        }
        notifyDataSetChanged()
        onSelectionChanged(selectedIds.size)
    }

    fun toggleSelectAll() {
        if (selectedIds.size == items.size) {
            selectedIds.clear()
        } else {
            selectedIds.clear()
            selectedIds.addAll(items.map { it.id })
        }
        notifyDataSetChanged()
        onSelectionChanged(selectedIds.size)
    }

    fun getSelectedItems(): List<SavedVideoItem> {
        return items.filter { it.id in selectedIds }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VideoViewHolder {
        val binding = ItemVideoCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VideoViewHolder(binding)
    }

    override fun onBindViewHolder(holder: VideoViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class VideoViewHolder(private val b: ItemVideoCardBinding) : RecyclerView.ViewHolder(b.root) {

        fun bind(item: SavedVideoItem) {
            val pinned = VideoMetaStore.isPinned(context, item.id)
            val tags = VideoMetaStore.getTags(context, item.id)

            b.tvVideoTitle.text = item.displayName
            val sizeMb = item.sizeBytes / (1024.0 * 1024.0)
            val dateStr = dateFmt.format(Date(item.dateAddedSec * 1000L))
            b.tvVideoMeta.text = "$dateStr · ${"%.1f".format(sizeMb)} MB"

            val sec = (item.durationMs / 1000L).coerceAtLeast(0L)
            b.tvDurationBadge.text = String.format("%02d:%02d", sec / 60, sec % 60)
            b.tvPinnedBadge.visibility = if (pinned) View.VISIBLE else View.GONE

            b.tvModeTag.text = when {
                item.displayName.contains("Replay", ignoreCase = true) -> context.getString(R.string.library_tag_replay)
                item.displayName.contains("Auto", ignoreCase = true) -> context.getString(R.string.library_tag_auto)
                item.displayName.contains("Merged", ignoreCase = true) -> context.getString(R.string.library_tag_merged)
                item.displayName.contains("RawScreen", ignoreCase = true) -> context.getString(R.string.library_tag_raw)
                else -> context.getString(R.string.library_tag_shizuku)
            }

            if (tags.isNotEmpty()) {
                b.tvCustomTags.visibility = View.VISIBLE
                b.tvCustomTags.text = tags.joinToString("  ") { "#$it" }
            } else {
                b.tvCustomTags.visibility = View.GONE
            }

            // Multi-select & default-collapsed action bar state
            val isExpanded = !isMultiSelectMode && (expandedVideoId == item.id)
            b.cbSelect.visibility = if (isMultiSelectMode) View.VISIBLE else View.GONE
            b.tvExpandChevron.visibility = if (isMultiSelectMode) View.GONE else View.VISIBLE
            b.tvExpandChevron.text = if (isExpanded) "▴" else "▾"
            b.layoutCardActions.visibility = if (isExpanded) View.VISIBLE else View.GONE
            b.cbSelect.setOnCheckedChangeListener(null)
            b.cbSelect.isChecked = item.id in selectedIds
            b.cbSelect.setOnCheckedChangeListener { _, checked ->
                if (checked) selectedIds.add(item.id) else selectedIds.remove(item.id)
                onSelectionChanged(selectedIds.size)
            }

            // Async thumbnail
            b.ivThumb.tag = item.id
            val cached = thumbCache.get(item.id)
            if (cached != null) {
                b.ivThumb.setImageBitmap(cached)
            } else {
                b.ivThumb.setImageDrawable(null)
                scope.launch(Dispatchers.IO) {
                    val bmp = loadVideoThumbnail(item)
                    if (bmp != null) {
                        thumbCache.put(item.id, bmp)
                        withContext(Dispatchers.Main) {
                            if (b.ivThumb.tag == item.id) {
                                b.ivThumb.setImageBitmap(bmp)
                            }
                        }
                    }
                }
            }

            b.root.setOnClickListener {
                if (isMultiSelectMode) {
                    if (item.id in selectedIds) selectedIds.remove(item.id) else selectedIds.add(item.id)
                    b.cbSelect.isChecked = item.id in selectedIds
                    onSelectionChanged(selectedIds.size)
                } else {
                    val prevId = expandedVideoId
                    expandedVideoId = if (prevId == item.id) null else item.id
                    if (prevId != null && prevId != item.id) {
                        val prevIdx = items.indexOfFirst { it.id == prevId }
                        if (prevIdx >= 0) notifyItemChanged(prevIdx)
                    }
                    val curIdx = bindingAdapterPosition
                    if (curIdx >= 0) notifyItemChanged(curIdx) else notifyDataSetChanged()
                }
            }
            b.root.setOnLongClickListener {
                if (!isMultiSelectMode) {
                    onOpenMenu(item)
                }
                true
            }
            b.btnPlay.setOnClickListener { onPlay(item) }
            b.btnShare.setOnClickListener { onShare(item) }
            b.btnTags.setOnClickListener { onManageTags(item) }
            b.btnMore.setOnClickListener { onOpenMenu(item) }
        }

        private fun loadVideoThumbnail(item: SavedVideoItem): Bitmap? {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(item.uri, Size(240, 170), null)
                } else {
                    null
                }
            } catch (_: Throwable) {
                null
            }
        }
    }
}
