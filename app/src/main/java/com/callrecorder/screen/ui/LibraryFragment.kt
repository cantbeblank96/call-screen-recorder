package com.callrecorder.screen.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.callrecorder.screen.MainActivity
import com.callrecorder.screen.R
import com.callrecorder.screen.databinding.FragmentLibraryBinding
import com.callrecorder.screen.recorder.GallerySaver
import com.callrecorder.screen.recorder.RawVideoRecord
import com.callrecorder.screen.recorder.RecorderStateHolder
import com.callrecorder.screen.recorder.SavedVideoItem
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class LibraryFragment : Fragment() {

    private var _binding: FragmentLibraryBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: VideoLibraryAdapter
    private var allVideos: List<SavedVideoItem> = emptyList()
    private var currentFilterId: Int = R.id.chipFilterAll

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
            onRename = ::promptRenameVideo,
            onDelete = ::promptDeleteVideo
        )
        binding.rvVideos.layoutManager = LinearLayoutManager(requireContext())
        binding.rvVideos.adapter = adapter

        binding.btnRefreshLibrary.setOnClickListener { loadVideos() }
        binding.chipGroupFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            currentFilterId = checkedIds.firstOrNull() ?: R.id.chipFilterAll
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

    fun loadVideos() {
        if (_binding == null) return
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val videos = GallerySaver.listSavedVideos(ctx, 100)
            val rawFiles = GallerySaver.listRawVideos(ctx)
            withContext(Dispatchers.Main) {
                if (_binding == null) return@withContext
                allVideos = videos
                val totalMb = videos.sumOf { it.sizeBytes } / (1024.0 * 1024.0)
                binding.tvLibrarySummary.text = "共 ${videos.size} 个视频 · 占用 ${"%.1f".format(totalMb)} MB · 已同步相册"

                if (rawFiles.isNotEmpty()) {
                    binding.btnManageRawVideos.visibility = View.VISIBLE
                    binding.btnManageRawVideos.text = "管理 ${rawFiles.size} 个未合成的方案 A 无声原片"
                } else {
                    binding.btnManageRawVideos.visibility = View.GONE
                }
                applyFilter()
            }
        }
    }

    private fun applyFilter() {
        val filtered = when (currentFilterId) {
            R.id.chipFilterReplay -> allVideos.filter { it.displayName.contains("Replay", ignoreCase = true) }
            R.id.chipFilterAuto -> allVideos.filter { it.displayName.contains("Auto", ignoreCase = true) }
            R.id.chipFilterManual -> allVideos.filter { it.displayName.contains("Shizuku", ignoreCase = true) }
            R.id.chipFilterMerged -> allVideos.filter {
                it.displayName.contains("Merged", ignoreCase = true) ||
                    it.displayName.contains("RawScreen", ignoreCase = true)
            }
            else -> allVideos
        }
        adapter.submitList(filtered)
        binding.tvEmptyLibrary.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun playVideo(item: SavedVideoItem) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(item.uri, "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(requireContext(), "未找到可用的视频播放器", Toast.LENGTH_SHORT).show()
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
            Toast.makeText(requireContext(), "分享失败", Toast.LENGTH_SHORT).show()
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
                            Toast.makeText(requireContext(), if (ok) "重命名成功" else "重命名失败", Toast.LENGTH_SHORT).show()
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
                    withContext(Dispatchers.Main) {
                        Toast.makeText(requireContext(), if (ok) "已删除" else "删除失败", Toast.LENGTH_SHORT).show()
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
            val mb = f.length() / (1024.0 * 1024.0)
            "${f.name} (${"%.1f".format(mb)} MB)"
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
                        Toast.makeText(requireContext(), "已删除原片", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
