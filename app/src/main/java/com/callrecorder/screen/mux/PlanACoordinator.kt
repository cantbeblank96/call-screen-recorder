package com.callrecorder.screen.mux

import android.content.Context
import android.net.Uri
import com.callrecorder.screen.i18n.tr
import com.callrecorder.screen.recorder.GallerySaver
import com.callrecorder.screen.recorder.RawVideoRecord
import com.callrecorder.screen.recorder.RecorderStateHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Coordinates Plan A post-recording workflow:
 * 1. Polls OEM call recording folders for up to 10 seconds to auto-detect a matching recording.
 * 2. Computes timestamp offset and runs [AudioVideoMuxer].
 * 3. Supports manual audio selection + offset fine-tuning at any time.
 */
object PlanACoordinator {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun autoMatchAndMux(context: Context, rawVideo: RawVideoRecord) {
        scope.launch {
            RecorderStateHolder.update {
                it.copy(
                    isMuxing = true,
                    statusMessage = context.tr(
                        "方案 A：正在扫描系统通话录音目录并等待文件落盘...",
                        "Plan A: Scanning system call recording folders...",
                        "方案 A：正在掃描系統通話錄音目錄並等待檔案寫入..."
                    )
                )
            }

            var bestMatch: CandidateCallAudio? = null
            // Retry 5 times (every 2s) in case the call just ended and OS is still flushing the m4a file
            for (attempt in 1..5) {
                val matches = CallRecordingScanner.findMatchingRecordings(
                    context,
                    rawVideo.startWallTimeMs,
                    rawVideo.endWallTimeMs
                )
                if (matches.isNotEmpty()) {
                    bestMatch = matches.first()
                    break
                }
                if (attempt < 5) delay(2000L)
            }

            if (bestMatch == null) {
                RecorderStateHolder.update {
                    it.copy(
                        isMuxing = false,
                        pendingRawVideo = rawVideo,
                        planANoMatchEventId = System.currentTimeMillis(),
                        statusMessage = context.tr(
                            "未在本次录屏时间段内找到新的系统通话录音（荣耀/华为部分机型暂不支持微信通话自动录音，仅支持普通电话录音）。可点击下方“从系统录音列表选”或“手动选音频”测试合成。",
                            "No matching system call recording found for this timeframe (some Honor/Huawei devices only record cellular calls, not WeChat). Use Pick System Recording or Pick Audio File below.",
                            "未在本次錄影時間段內找到新的系統通話錄音（榮耀／華為部分機型暫不支援微信通話自動錄音，僅支援一般電話錄音）。可點擊下方「從系統錄音列表選」或「手動選音訊」測試合成。"
                        )
                    )
                }
                return@launch
            }

            val autoOffsetMs = rawVideo.startWallTimeMs - bestMatch.estimatedStartMs
            performMux(
                context = context,
                rawVideo = rawVideo,
                audioUri = Uri.fromFile(bestMatch.file),
                audioLabel = bestMatch.file.name,
                offsetMs = autoOffsetMs
            )
        }
    }

    fun manualMux(
        context: Context,
        rawVideo: RawVideoRecord,
        audioUri: Uri,
        audioLabel: String,
        offsetMs: Long
    ) {
        scope.launch {
            performMux(context, rawVideo, audioUri, audioLabel, offsetMs)
        }
    }

    private fun performMux(
        context: Context,
        rawVideo: RawVideoRecord,
        audioUri: Uri,
        audioLabel: String,
        offsetMs: Long
    ) {
        val offsetStr = "%.1f".format(offsetMs / 1000.0)
        RecorderStateHolder.update {
            it.copy(
                isMuxing = true,
                statusMessage = context.tr(
                    "正在无损合成音视频（$audioLabel，偏移 ${offsetStr}s）...",
                    "Muxing audio & video ($audioLabel, offset ${offsetStr}s)...",
                    "正在無損合成音訊與影片（$audioLabel，偏移 ${offsetStr}s）..."
                )
            )
        }

        val videoFile = File(rawVideo.filePath)
        val tempOut = File(context.cacheDir, GallerySaver.generateFileName("Merged"))
        val res = AudioVideoMuxer.mux(context, videoFile, audioUri, tempOut, offsetMs)

        res.onSuccess { mergedFile ->
            val galleryName = GallerySaver.generateFileName("CallRec_Merged")
            val uri = GallerySaver.saveVideoToGallery(context, mergedFile, galleryName)
            val saveDir = GallerySaver.getCurrentRelativeDir(context)
            mergedFile.delete()
            RecorderStateHolder.update {
                it.copy(
                    isMuxing = false,
                    lastOutputUri = uri?.toString(),
                    lastOutputPath = if (uri != null) "$saveDir/$galleryName" else null,
                    statusMessage = if (uri != null) {
                        context.tr(
                            "方案 A 合成成功！已保存到：$saveDir/$galleryName（音频：$audioLabel）",
                            "Plan A mux complete! Saved to: $saveDir/$galleryName (Audio: $audioLabel)",
                            "方案 A 合成成功！已儲存到：$saveDir/$galleryName（音訊：$audioLabel）"
                        )
                    } else {
                        context.tr(
                            "音视频合成成功，但写入相册失败",
                            "Mux succeeded, but failed to save to gallery",
                            "音視訊合成成功，但寫入相簿失敗"
                        )
                    }
                )
            }
        }.onFailure { err ->
            tempOut.delete()
            RecorderStateHolder.update {
                it.copy(
                    isMuxing = false,
                    statusMessage = context.tr("合成失败：${err.message}", "Mux failed: ${err.message}", "合成失敗：${err.message}")
                )
            }
        }
    }
}
