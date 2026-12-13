package com.callrecorder.screen.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.callrecorder.screen.databinding.ItemVideoCardBinding
import com.callrecorder.screen.recorder.SavedVideoItem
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
    private val onRename: (SavedVideoItem) -> Unit,
    private val onDelete: (SavedVideoItem) -> Unit
) : RecyclerView.Adapter<VideoLibraryAdapter.VideoViewHolder>() {

    private var items: List<SavedVideoItem> = emptyList()
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)

    private val thumbCache = object : LruCache<Long, Bitmap>(24) {}

    fun submitList(newItems: List<SavedVideoItem>) {
        items = newItems
        notifyDataSetChanged()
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
            b.tvVideoTitle.text = item.displayName
            val sizeMb = item.sizeBytes / (1024.0 * 1024.0)
            val dateStr = dateFmt.format(Date(item.dateAddedSec * 1000L))
            b.tvVideoMeta.text = "$dateStr · ${"%.1f".format(sizeMb)} MB"

            val sec = (item.durationMs / 1000L).coerceAtLeast(0L)
            b.tvDurationBadge.text = String.format("%02d:%02d", sec / 60, sec % 60)

            b.tvModeTag.text = when {
                item.displayName.contains("Replay", ignoreCase = true) -> "🏷 回溯录制"
                item.displayName.contains("Auto", ignoreCase = true) -> "🏷 通话自动录制"
                item.displayName.contains("Merged", ignoreCase = true) -> "🏷 方案 A 音画合成"
                item.displayName.contains("RawScreen", ignoreCase = true) -> "🏷 无声录屏"
                else -> "🏷 方案 B · Shizuku 实时"
            }

            // Load thumbnail asynchronously with memory cache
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

            b.ivThumb.setOnClickListener { onPlay(item) }
            b.btnPlay.setOnClickListener { onPlay(item) }
            b.btnShare.setOnClickListener { onShare(item) }
            b.btnRename.setOnClickListener { onRename(item) }
            b.btnDelete.setOnClickListener { onDelete(item) }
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
