package com.callrecorder.screen.ui

import android.content.Context
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.LifecycleCoroutineScope
import com.callrecorder.screen.mux.MediaProcessJob
import com.callrecorder.screen.mux.MediaProcessService
import com.callrecorder.screen.mux.ProcessJobKind
import com.callrecorder.screen.recorder.VideoNode
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.RangeSlider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Interactive video trim dialog with real-time frame preview & RangeSlider.
 * Dispatches work to [MediaProcessService] so trimming runs in the background.
 */
object VideoTrimDialog {

    fun show(context: Context, scope: LifecycleCoroutineScope, node: VideoNode) {
        val uri = node.parsedUri()
        if (uri == null || node.isAudio) {
            Toast.makeText(context, "仅支持对有效视频文件进行剪辑", Toast.LENGTH_SHORT).show()
            return
        }

        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(6))
        }

        val previewIv = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(168)).apply {
                bottomMargin = dp(10)
            }
            setBackgroundColor(Color.parseColor("#181A1F"))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        root.addView(previewIv)

        val tvRange = TextView(context).apply {
            text = "正在读取视频时长…"
            textSize = 13.5f
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, dp(4))
        }
        root.addView(tvRange)

        val rangeSlider = RangeSlider(context).apply {
            valueFrom = 0f
            valueTo = 10f
            values = listOf(0f, 10f)
            isEnabled = false
        }
        root.addView(rangeSlider)

        val radioGroup = RadioGroup(context).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, dp(6), 0, dp(4))
        }
        val rbLossless = RadioButton(context).apply {
            id = android.view.View.generateViewId()
            text = "⚡ 极速无损剪辑（秒级完成 · 保持原画质）"
            textSize = 13f
            isChecked = true
        }
        val rbAccurate = RadioButton(context).apply {
            id = android.view.View.generateViewId()
            text = "🎯 精确到帧剪辑（重编码 · 精准起止时间点）"
            textSize = 13f
        }
        radioGroup.addView(rbLossless)
        radioGroup.addView(rbAccurate)
        root.addView(radioGroup)

        val cbDeleteOrig = CheckBox(context).apply {
            text = "剪辑完成后删除原视频（原节点将保留为树中空节点）"
            textSize = 12.5f
            isChecked = false
        }
        root.addView(cbDeleteOrig)

        var totalDurMs = node.durationMs.coerceAtLeast(1000L)
        var startMs = 0L
        var endMs = totalDurMs
        var previewJob: Job? = null

        fun fmtMs(ms: Long): String {
            val s = (ms / 1000L).coerceAtLeast(0L)
            return String.format("%02d:%02d", s / 60, s % 60)
        }

        fun updateRangeLabel() {
            val span = (endMs - startMs).coerceAtLeast(0L)
            tvRange.text = "保留区间：${fmtMs(startMs)} → ${fmtMs(endMs)}（剪出时长 ${fmtMs(span)}）"
        }

        fun loadFrameAt(timeMs: Long) {
            previewJob?.cancel()
            previewJob = scope.launch(Dispatchers.IO) {
                val bmp = try {
                    val mmr = MediaMetadataRetriever()
                    mmr.setDataSource(context.applicationContext, uri)
                    val frame = mmr.getFrameAtTime(timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    mmr.release()
                    frame
                } catch (_: Throwable) {
                    null
                }
                if (bmp != null) {
                    withContext(Dispatchers.Main) {
                        previewIv.setImageBitmap(bmp)
                    }
                }
            }
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("✂️ 剪辑视频：${node.displayName}")
            .setView(root)
            .setPositiveButton("提交后台剪辑") { _, _ ->
                if (endMs - startMs < 1000L) {
                    Toast.makeText(context, "剪辑时长请至少保留 1 秒", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                MediaProcessService.enqueue(
                    context,
                    MediaProcessJob(
                        parentNodeId = node.nodeId,
                        inputUri = uri,
                        sourceDisplayName = node.displayName,
                        sourceSizeBytes = node.sizeBytes,
                        deleteOriginalOnSuccess = cbDeleteOrig.isChecked,
                        kind = ProcessJobKind.Trim(
                            startMs = startMs,
                            endMs = endMs,
                            losslessFast = rbLossless.isChecked
                        )
                    )
                )
                Toast.makeText(context, "已开始后台剪辑，完成后自动挂载到当前录像组", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()

        scope.launch(Dispatchers.IO) {
            val detectedDur = try {
                val mmr = MediaMetadataRetriever()
                mmr.setDataSource(context.applicationContext, uri)
                val d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val firstFrame = mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                mmr.release()
                d to firstFrame
            } catch (_: Throwable) {
                0L to null
            }

            withContext(Dispatchers.Main) {
                if (!dialog.isShowing) return@withContext
                if (detectedDur.second != null) previewIv.setImageBitmap(detectedDur.second)
                totalDurMs = maxOf(detectedDur.first, node.durationMs, 2000L)
                val maxSec = (totalDurMs / 1000f).coerceAtLeast(2f)
                rangeSlider.valueFrom = 0f
                rangeSlider.valueTo = maxSec
                rangeSlider.setMinSeparationValue(1f.coerceAtMost(maxSec / 2f))
                rangeSlider.values = listOf(0f, maxSec)
                rangeSlider.isEnabled = true
                startMs = 0L
                endMs = totalDurMs
                updateRangeLabel()

                var prevStart = 0f
                rangeSlider.addOnChangeListener { slider, _, fromUser ->
                    val vals = slider.values
                    if (vals.size >= 2) {
                        val s = vals[0]
                        val e = vals[1]
                        startMs = (s * 1000L).toLong()
                        endMs = (e * 1000L).toLong()
                        updateRangeLabel()
                        if (fromUser) {
                            val activeTimeMs = if (s != prevStart) startMs else endMs
                            prevStart = s
                            loadFrameAt(activeTimeMs)
                        }
                    }
                }
            }
        }
    }
}
