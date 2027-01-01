package com.callrecorder.screen.mux

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.callrecorder.screen.i18n.tr
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.min

enum class TranscodePreset(
    val id: String,
    val title: String,
    val subtitle: String,
    val suffix: String,
    val isAudioOnly: Boolean,
    val useHevc: Boolean,
    val maxShortEdge: Int,
    val videoBitrate: Int,
    val targetFps: Int
) {
    HEVC_720P_COMPACT(
        id = "hevc_720p",
        title = "H.265 720P · 高效压缩",
        subtitle = "体积缩小约 70% · 推荐存档",
        suffix = "_H265",
        isAudioOnly = false,
        useHevc = true,
        maxShortEdge = 720,
        videoBitrate = 1_400_000,
        targetFps = 15
    ),
    AVC_720P_COMPAT(
        id = "avc_720p",
        title = "H.264 720P · 兼容压缩",
        subtitle = "体积缩小约 60% · 全平台兼容",
        suffix = "_720p",
        isAudioOnly = false,
        useHevc = false,
        maxShortEdge = 720,
        videoBitrate = 1_800_000,
        targetFps = 20
    ),
    AVC_540P_WECHAT(
        id = "avc_540p",
        title = "H.264 540P · 极速小体积",
        subtitle = "体积缩小 80%+ · 方便微信发送",
        suffix = "_540p",
        isAudioOnly = false,
        useHevc = false,
        maxShortEdge = 540,
        videoBitrate = 900_000,
        targetFps = 15
    ),
    AUDIO_ONLY_M4A(
        id = "audio_m4a",
        title = "提取纯语音 · M4A",
        subtitle = "保留原音质 · 1 小时约 25 MB",
        suffix = "_Audio",
        isAudioOnly = true,
        useHevc = false,
        maxShortEdge = 0,
        videoBitrate = 0,
        targetFps = 0
    );

    companion object {
        fun fromId(id: String?): TranscodePreset =
            entries.firstOrNull { it.id == id } ?: HEVC_720P_COMPACT
    }

    fun localizedTitle(context: Context): String = when (this) {
        HEVC_720P_COMPACT -> context.tr("H.265 720P · 高效压缩", "H.265 720P · Compact", "H.265 720P · 高效壓縮")
        AVC_720P_COMPAT -> context.tr("H.264 720P · 兼容压缩", "H.264 720P · Compatible", "H.264 720P · 相容壓縮")
        AVC_540P_WECHAT -> context.tr("H.264 540P · 极速小体积", "H.264 540P · Tiny", "H.264 540P · 極速小體積")
        AUDIO_ONLY_M4A -> context.tr("提取纯语音 · M4A", "Extract Audio · M4A", "提取純語音 · M4A")
    }

    fun localizedSubtitle(context: Context): String = when (this) {
        HEVC_720P_COMPACT -> context.tr("体积缩小约 70% · 推荐存档", "~70% smaller · Recommended", "體積縮小約 70% · 推薦存檔")
        AVC_720P_COMPAT -> context.tr("体积缩小约 60% · 全平台兼容", "~60% smaller · Universal", "體積縮小約 60% · 全平台相容")
        AVC_540P_WECHAT -> context.tr("体积缩小 80%+ · 方便微信发送", "80%+ smaller · Easy sharing", "體積縮小 80%+ · 方便分享傳送")
        AUDIO_ONLY_M4A -> context.tr("保留原音质 · 1 小时约 25 MB", "Original audio · ~25 MB/hr", "保留原音質 · 1 小時約 25 MB")
    }

    fun shortTitle(context: Context): String = when (this) {
        HEVC_720P_COMPACT -> "H.265 720P"
        AVC_720P_COMPAT -> "H.264 720P"
        AVC_540P_WECHAT -> "H.264 540P"
        AUDIO_ONLY_M4A -> context.tr("提取纯语音", "Extract Audio", "提取純語音")
    }
}

/** Normalized upright display-space rectangle [0..1] (origin at top-left of visual video). */
data class MosaicRegion(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

data class MosaicSpec(
    val regions: List<MosaicRegion>,
    val solidBlockMode: Boolean = false, // false = pixelate mosaic, true = solid charcoal privacy mask
    val blockDensity: Int = 36,          // higher = finer blocks, lower = coarser blocks (16..64)
    val startMs: Long = 0L,              // 0 = from beginning
    val endMs: Long = -1L,               // -1 = until end
    val compactOutput: Boolean = false   // false = preserve clarity, true = also compress 720P
)

data class TranscodeResult(
    val ok: Boolean,
    val outputFile: File? = null,
    val actualCodecLabel: String = "",
    val outputSizeBytes: Long = 0L,
    val durationMs: Long = 0L,
    val resolution: String = "",
    val error: String = ""
)

/**
 * Pure-Android hardware MediaCodec + EGL14/GLES20 media processing engine (zero FFmpeg bloat):
 * - Video compression & format conversion (H.265 HEVC / H.264 AVC)
 * - Zero-reencode M4A audio extraction
 * - Lossless fast keyframe video trim & frame-accurate re-encode trim
 * - GPU-accelerated GLES20 fragment-shader region mosaic / privacy redaction
 */
object VideoTranscoder {

    private const val TAG = "VideoTranscoder"
    const val MAX_MOSAIC_REGIONS = 12

    fun transcode(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        preset: TranscodePreset,
        isCancelled: () -> Boolean,
        onProgress: (percent: Int) -> Unit
    ): TranscodeResult {
        return if (preset.isAudioOnly) {
            extractAudioM4a(context, inputUri, outputFile, isCancelled, onProgress)
        } else {
            processVideoMp4(
                context = context,
                inputUri = inputUri,
                outputFile = outputFile,
                maxShortEdge = preset.maxShortEdge,
                videoBitrate = preset.videoBitrate,
                targetFps = preset.targetFps,
                useHevc = preset.useHevc,
                trimStartUs = 0L,
                trimEndUs = -1L,
                mosaicSpec = null,
                isCancelled = isCancelled,
                onProgress = onProgress
            )
        }
    }

    /**
     * Video trimming:
     * - [losslessFast] == true: direct MediaExtractor + MediaMuxer stream copy (instant, original quality).
     * - [losslessFast] == false: frame-accurate hardware decode/encode trim.
     */
    fun trimVideo(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        startMs: Long,
        endMs: Long,
        losslessFast: Boolean,
        isCancelled: () -> Boolean,
        onProgress: (percent: Int) -> Unit
    ): TranscodeResult {
        val safeStartUs = (startMs.coerceAtLeast(0L)) * 1000L
        val safeEndUs = (endMs.coerceAtLeast(startMs + 500L)) * 1000L
        return if (losslessFast) {
            trimVideoLossless(context, inputUri, outputFile, safeStartUs, safeEndUs, isCancelled, onProgress)
        } else {
            processVideoMp4(
                context = context,
                inputUri = inputUri,
                outputFile = outputFile,
                maxShortEdge = 0, // preserve source resolution
                videoBitrate = 0, // auto bitrate based on resolution
                targetFps = 0,    // preserve source fps
                useHevc = false,
                trimStartUs = safeStartUs,
                trimEndUs = safeEndUs,
                mosaicSpec = null,
                isCancelled = isCancelled,
                onProgress = onProgress
            )
        }
    }

    /** Hardware GPU region mosaic / privacy redaction. */
    fun applyMosaic(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        mosaicSpec: MosaicSpec,
        isCancelled: () -> Boolean,
        onProgress: (percent: Int) -> Unit
    ): TranscodeResult {
        if (mosaicSpec.regions.isEmpty()) {
            return TranscodeResult(false, error = context.tr("请至少框选一个打码区域", "Please select at least one blur region", "請至少框選一個打碼區域"))
        }
        return processVideoMp4(
            context = context,
            inputUri = inputUri,
            outputFile = outputFile,
            maxShortEdge = if (mosaicSpec.compactOutput) 720 else 0,
            videoBitrate = if (mosaicSpec.compactOutput) 1_800_000 else 0,
            targetFps = if (mosaicSpec.compactOutput) 20 else 0,
            useHevc = false,
            trimStartUs = 0L,
            trimEndUs = -1L,
            mosaicSpec = mosaicSpec,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
    }

    private fun extractAudioM4a(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit
    ): TranscodeResult {
        var extractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        return try {
            extractor = MediaExtractor().apply { setDataSource(context, inputUri, null) }
            val audioTrack = findTrack(extractor, "audio/")
                ?: return TranscodeResult(false, error = context.tr("该视频不含音频轨，无法提取纯语音", "This video has no audio track", "此影片不含音訊軌，無法提取純語音"))
            val audioFormat = extractor.getTrackFormat(audioTrack)
            val durationUs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) {
                audioFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            } else 1L
            extractor.selectTrack(audioTrack)

            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocate(256 * 1024)
            val info = MediaCodec.BufferInfo()
            var lastPct = -1
            while (true) {
                if (isCancelled()) return TranscodeResult(false, error = context.tr("已取消", "Cancelled", "已取消"))
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                val pts = extractor.sampleTime
                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = pts.coerceAtLeast(0L)
                info.flags = mapExtractorFlagsToCodecFlags(extractor.sampleFlags)
                muxer.writeSampleData(outAudioTrack, buffer, info)
                extractor.advance()

                val pct = ((pts * 100L) / durationUs).toInt().coerceIn(0, 99)
                if (pct != lastPct) {
                    lastPct = pct
                    onProgress(pct)
                }
            }
            onProgress(100)
            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null

            val len = outputFile.length()
            if (len <= 0L) {
                TranscodeResult(false, error = context.tr("导出音频文件为空", "Exported audio file is empty", "匯出音訊檔案為空"))
            } else {
                TranscodeResult(
                    ok = true,
                    outputFile = outputFile,
                    actualCodecLabel = "M4A / AAC",
                    outputSizeBytes = len,
                    durationMs = durationUs / 1000L
                )
            }
        } catch (t: Throwable) {
            Log.e(TAG, "extractAudioM4a failed", t)
            outputFile.delete()
            TranscodeResult(false, error = t.message ?: context.tr("提取音频失败", "Audio extraction failed", "提取音訊失敗"))
        } finally {
            try { if (muxerStarted) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
            try { extractor?.release() } catch (_: Throwable) {}
        }
    }

    private fun trimVideoLossless(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        startUs: Long,
        endUs: Long,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit
    ): TranscodeResult {
        var videoExt: MediaExtractor? = null
        var audioExt: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        return try {
            videoExt = MediaExtractor().apply { setDataSource(context, inputUri, null) }
            val vTrack = findTrack(videoExt, "video/")
                ?: return TranscodeResult(false, error = context.tr("未找到视频轨", "No video track found", "找不到影片軌"))
            val vFmt = videoExt.getTrackFormat(vTrack)
            val srcW = vFmt.getInteger(MediaFormat.KEY_WIDTH)
            val srcH = vFmt.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = if (vFmt.containsKey(MediaFormat.KEY_ROTATION)) vFmt.getInteger(MediaFormat.KEY_ROTATION) else 0
            videoExt.selectTrack(vTrack)
            videoExt.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val actualStartUs = videoExt.sampleTime.coerceAtLeast(0L)

            var aFmt: MediaFormat? = null
            val tmpAudio = MediaExtractor().apply { setDataSource(context, inputUri, null) }
            val aTrack = findTrack(tmpAudio, "audio/")
            if (aTrack != null) {
                aFmt = tmpAudio.getTrackFormat(aTrack)
                tmpAudio.selectTrack(aTrack)
                tmpAudio.seekTo(actualStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                audioExt = tmpAudio
            } else {
                tmpAudio.release()
            }

            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotation != 0) muxer.setOrientationHint(rotation)
            val outV = muxer.addTrack(vFmt)
            val outA = if (aFmt != null) muxer.addTrack(aFmt) else -1
            muxer.start()
            muxerStarted = true

            val maxInput = runCatching {
                vFmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            }.getOrDefault(0)
            val buf = ByteBuffer.allocate(maxOf(maxInput, 4 * 1024 * 1024))
            val info = MediaCodec.BufferInfo()
            val spanUs = (endUs - actualStartUs).coerceAtLeast(1L)
            var lastVideoPtsUs = 0L
            var lastPct = -1

            while (true) {
                if (isCancelled()) {
                    outputFile.delete()
                    return TranscodeResult(false, error = context.tr("已取消", "Cancelled", "已取消"))
                }
                val pts = videoExt.sampleTime
                if (pts < 0L || pts > endUs) break
                val sz = videoExt.readSampleData(buf, 0)
                if (sz < 0) break
                val relPts = (pts - actualStartUs).coerceAtLeast(0L)
                info.offset = 0
                info.size = sz
                info.presentationTimeUs = relPts
                info.flags = mapExtractorFlagsToCodecFlags(videoExt.sampleFlags)
                muxer.writeSampleData(outV, buf, info)
                lastVideoPtsUs = relPts
                videoExt.advance()

                val pct = ((relPts * 80L) / spanUs).toInt().coerceIn(0, 80)
                if (pct != lastPct) {
                    lastPct = pct
                    onProgress(pct)
                }
            }

            if (audioExt != null && outA >= 0) {
                var lastAPts = -1L
                while (true) {
                    if (isCancelled()) {
                        outputFile.delete()
                        return TranscodeResult(false, error = context.tr("已取消", "Cancelled", "已取消"))
                    }
                    val aPts = audioExt.sampleTime
                    if (aPts < 0L || aPts > endUs) break
                    val sz = audioExt.readSampleData(buf, 0)
                    if (sz < 0) break
                    if (aPts >= actualStartUs) {
                        val relPts = (aPts - actualStartUs).coerceAtLeast(0L)
                        if (relPts >= lastAPts) {
                            info.offset = 0
                            info.size = sz
                            info.presentationTimeUs = relPts
                            info.flags = mapExtractorFlagsToCodecFlags(audioExt.sampleFlags)
                            muxer.writeSampleData(outA, buf, info)
                            lastAPts = relPts
                        }
                    }
                    audioExt.advance()
                }
            }

            onProgress(100)
            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null

            val len = outputFile.length()
            if (len <= 0L) {
                outputFile.delete()
                TranscodeResult(false, error = context.tr("剪辑输出为空", "Trimmed output is empty", "剪輯輸出為空"))
            } else {
                TranscodeResult(
                    ok = true,
                    outputFile = outputFile,
                    actualCodecLabel = context.tr("无损剪辑 · ${srcW}x${srcH}", "Lossless Trim · ${srcW}x${srcH}", "無損剪輯 · ${srcW}x${srcH}"),
                    outputSizeBytes = len,
                    durationMs = lastVideoPtsUs / 1000L,
                    resolution = "${srcW}x${srcH}"
                )
            }
        } catch (t: Throwable) {
            Log.e(TAG, "trimVideoLossless failed", t)
            outputFile.delete()
            TranscodeResult(false, error = t.message ?: context.tr("无损剪辑失败", "Lossless trim failed", "無損剪輯失敗"))
        } finally {
            try { if (muxerStarted) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
            try { videoExt?.release() } catch (_: Throwable) {}
            try { audioExt?.release() } catch (_: Throwable) {}
        }
    }

    private fun processVideoMp4(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        maxShortEdge: Int,
        videoBitrate: Int,
        targetFps: Int,
        useHevc: Boolean,
        trimStartUs: Long,
        trimEndUs: Long,
        mosaicSpec: MosaicSpec?,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit
    ): TranscodeResult {
        var videoExtractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var eglInput: EglEncoderSurface? = null
        var glOutput: DecoderTextureSurface? = null

        return try {
            videoExtractor = MediaExtractor().apply { setDataSource(context, inputUri, null) }
            val vTrackIdx = findTrack(videoExtractor, "video/")
                ?: return TranscodeResult(false, error = context.tr("未找到视频轨", "No video track found", "找不到影片軌"))
            val inVideoFormat = videoExtractor.getTrackFormat(vTrackIdx)
            val inMime = inVideoFormat.getString(MediaFormat.KEY_MIME)
                ?: return TranscodeResult(false, error = context.tr("无法识别视频编码格式", "Unrecognized video codec format", "無法識別影片編碼格式"))
            val srcW = inVideoFormat.getInteger(MediaFormat.KEY_WIDTH)
            val srcH = inVideoFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = if (inVideoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                inVideoFormat.getInteger(MediaFormat.KEY_ROTATION)
            } else 0
            val totalDurationUs = if (inVideoFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inVideoFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            } else 1L

            val effectiveStartUs = trimStartUs.coerceAtLeast(0L)
            val effectiveEndUs = if (trimEndUs > effectiveStartUs) trimEndUs else totalDurationUs
            val expectedOutDurUs = (effectiveEndUs - effectiveStartUs).coerceAtLeast(1L)

            videoExtractor.selectTrack(vTrackIdx)
            if (effectiveStartUs > 0L) {
                videoExtractor.seekTo(effectiveStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            // Separate extractor for lossless audio track remuxing
            var inAudioFormat: MediaFormat? = null
            val tmpAudioExt = MediaExtractor().apply { setDataSource(context, inputUri, null) }
            val aTrackIdx = findTrack(tmpAudioExt, "audio/")
            if (aTrackIdx != null) {
                inAudioFormat = tmpAudioExt.getTrackFormat(aTrackIdx)
                tmpAudioExt.selectTrack(aTrackIdx)
                if (effectiveStartUs > 0L) {
                    tmpAudioExt.seekTo(effectiveStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                }
                audioExtractor = tmpAudioExt
            } else {
                tmpAudioExt.release()
            }

            val (outW, outH) = computeTargetSize(srcW, srcH, maxShortEdge)
            val effFps = if (targetFps > 0) targetFps else {
                if (inVideoFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    inVideoFormat.getInteger(MediaFormat.KEY_FRAME_RATE).coerceIn(15, 30)
                } else 24
            }
            val effBitrate = if (videoBitrate > 0) videoBitrate else {
                if (min(outW, outH) >= 1000) 4_500_000 else 2_500_000
            }

            var actualCodecLabel = if (useHevc) "H.265 (HEVC)" else "H.264 (AVC)"
            encoder = createHardwareVideoEncoder(outW, outH, effBitrate, effFps, useHevc) { fellBack ->
                if (fellBack) actualCodecLabel = context.tr("H.264 (AVC·回落)", "H.264 (AVC Fallback)", "H.264 (AVC·回退)")
            }
            val encoderInputSurface = encoder.createInputSurface()
            encoder.start()

            eglInput = EglEncoderSurface(encoderInputSurface).apply { makeCurrent() }
            glOutput = DecoderTextureSurface(rotation, mosaicSpec)

            decoder = MediaCodec.createDecoderByType(inMime).apply {
                configure(inVideoFormat, glOutput.surface, null, 0)
                start()
            }

            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotation != 0) {
                muxer.setOrientationHint(rotation)
            }

            var muxVideoTrack = -1
            var muxAudioTrack = -1
            var videoExtractorDone = false
            var decoderDone = false
            var encoderDone = false
            var audioDone = audioExtractor == null

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            val audioBuf = ByteBuffer.allocate(256 * 1024)
            val audioInfo = MediaCodec.BufferInfo()

            val minFrameIntervalUs = if (targetFps > 0) (1_000_000L / targetFps) else 0L
            var lastRenderedOrigPtsUs = -1L
            var lastVideoWrittenPtsUs = 0L
            var lastAudioWrittenPtsUs = -1L
            var lastPct = -1

            val mosaicStartUs = (mosaicSpec?.startMs ?: 0L) * 1000L
            val mosaicEndUs = if (mosaicSpec != null && mosaicSpec.endMs > 0L) mosaicSpec.endMs * 1000L else Long.MAX_VALUE

            while (!encoderDone) {
                if (isCancelled()) {
                    outputFile.delete()
                    return TranscodeResult(false, error = context.tr("已取消", "Cancelled", "已取消"))
                }

                // 1. Feed video extractor -> decoder
                if (!videoExtractorDone) {
                    val inIdx = decoder.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        val pts = videoExtractor.sampleTime
                        val sampleSize = if (inBuf != null) videoExtractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0 || (trimEndUs > 0L && pts > effectiveEndUs + 200_000L)) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            videoExtractorDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts.coerceAtLeast(0L), 0)
                            videoExtractor.advance()
                        }
                    }
                }

                // 2. Drain decoder -> EGL Surface (with GPU mosaic shader) -> encoder
                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 5_000L)
                    if (outIdx >= 0) {
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val origPtsUs = decInfo.presentationTimeUs
                        val pastTrimEnd = trimEndUs > 0L && origPtsUs > effectiveEndUs
                        val inTrimWindow = origPtsUs >= effectiveStartUs && !pastTrimEnd
                        val hasData = decInfo.size > 0 && inTrimWindow
                        val shouldRender = hasData && (
                            lastRenderedOrigPtsUs < 0L ||
                                minFrameIntervalUs <= 0L ||
                                (origPtsUs - lastRenderedOrigPtsUs) >= (minFrameIntervalUs * 85L / 100L)
                            )

                        decoder.releaseOutputBuffer(outIdx, shouldRender)
                        if (shouldRender) {
                            if (glOutput.awaitNewImage(2_000L)) {
                                val mosaicActive = mosaicSpec != null &&
                                    origPtsUs >= mosaicStartUs &&
                                    origPtsUs <= mosaicEndUs
                                glOutput.drawImage(outW, outH, mosaicActive)
                                val outPtsUs = (origPtsUs - effectiveStartUs).coerceAtLeast(0L)
                                eglInput.setPresentationTime(outPtsUs * 1_000L)
                                eglInput.swapBuffers()
                                lastRenderedOrigPtsUs = origPtsUs
                            }
                        }
                        if (isEos || pastTrimEnd) {
                            decoderDone = true
                            encoder.signalEndOfInputStream()
                        }
                    }
                }

                // 3. Drain encoder -> MediaMuxer
                while (true) {
                    val encIdx = encoder.dequeueOutputBuffer(encInfo, 5_000L)
                    if (encIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        break
                    } else if (encIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            muxVideoTrack = muxer.addTrack(encoder.outputFormat)
                            if (inAudioFormat != null) {
                                muxAudioTrack = muxer.addTrack(inAudioFormat)
                            }
                            muxer.start()
                            muxerStarted = true
                        }
                    } else if (encIdx >= 0) {
                        val outBuf = encoder.getOutputBuffer(encIdx)
                        if (outBuf != null && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && encInfo.size > 0) {
                            if (muxerStarted && muxVideoTrack >= 0) {
                                outBuf.position(encInfo.offset)
                                outBuf.limit(encInfo.offset + encInfo.size)
                                muxer.writeSampleData(muxVideoTrack, outBuf, encInfo)
                                lastVideoWrittenPtsUs = encInfo.presentationTimeUs

                                val pct = ((encInfo.presentationTimeUs * 96L) / expectedOutDurUs).toInt().coerceIn(0, 96)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        val encEos = (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        encoder.releaseOutputBuffer(encIdx, false)
                        if (encEos) {
                            encoderDone = true
                            break
                        }
                    }
                }

                // 4. Interleave lossless audio samples within trim range
                if (muxerStarted && !audioDone && audioExtractor != null && muxAudioTrack >= 0) {
                    while (!audioDone) {
                        val aPts = audioExtractor.sampleTime
                        if (aPts < 0L || (trimEndUs > 0L && aPts > effectiveEndUs)) {
                            audioDone = true
                            break
                        }
                        val relAPts = aPts - effectiveStartUs
                        if (!encoderDone && relAPts > lastVideoWrittenPtsUs + 500_000L) {
                            break
                        }
                        val aSize = audioExtractor.readSampleData(audioBuf, 0)
                        if (aSize < 0) {
                            audioDone = true
                            break
                        }
                        if (aPts >= effectiveStartUs && relAPts > lastAudioWrittenPtsUs) {
                            audioInfo.offset = 0
                            audioInfo.size = aSize
                            audioInfo.presentationTimeUs = relAPts.coerceAtLeast(0L)
                            audioInfo.flags = mapExtractorFlagsToCodecFlags(audioExtractor.sampleFlags)
                            muxer.writeSampleData(muxAudioTrack, audioBuf, audioInfo)
                            lastAudioWrittenPtsUs = relAPts
                        }
                        audioExtractor.advance()
                    }
                }
            }

            // Flush trailing audio samples within trim window
            if (muxerStarted && !audioDone && audioExtractor != null && muxAudioTrack >= 0) {
                while (true) {
                    val aPts = audioExtractor.sampleTime
                    if (aPts < 0L || (trimEndUs > 0L && aPts > effectiveEndUs)) break
                    val aSize = audioExtractor.readSampleData(audioBuf, 0)
                    if (aSize < 0) break
                    val relAPts = aPts - effectiveStartUs
                    if (aPts >= effectiveStartUs && relAPts >= lastAudioWrittenPtsUs) {
                        audioInfo.offset = 0
                        audioInfo.size = aSize
                        audioInfo.presentationTimeUs = relAPts.coerceAtLeast(0L)
                        audioInfo.flags = mapExtractorFlagsToCodecFlags(audioExtractor.sampleFlags)
                        muxer.writeSampleData(muxAudioTrack, audioBuf, audioInfo)
                        lastAudioWrittenPtsUs = relAPts
                    }
                    audioExtractor.advance()
                }
            }

            onProgress(100)
            if (muxerStarted) {
                muxer.stop()
                muxerStarted = false
            }
            muxer.release()
            muxer = null

            val len = outputFile.length()
            if (len <= 0L) {
                outputFile.delete()
                TranscodeResult(false, error = context.tr("输出文件为空", "Output file is empty", "輸出檔案為空"))
            } else {
                TranscodeResult(
                    ok = true,
                    outputFile = outputFile,
                    actualCodecLabel = "$actualCodecLabel · ${outW}x${outH}",
                    outputSizeBytes = len,
                    durationMs = lastVideoWrittenPtsUs / 1000L,
                    resolution = "${outW}x${outH}"
                )
            }
        } catch (t: Throwable) {
            Log.e(TAG, "processVideoMp4 failed", t)
            outputFile.delete()
            TranscodeResult(false, error = t.message ?: context.tr("视频处理失败", "Video processing failed", "影片處理失敗"))
        } finally {
            try { decoder?.stop(); decoder?.release() } catch (_: Throwable) {}
            try { encoder?.stop(); encoder?.release() } catch (_: Throwable) {}
            try { glOutput?.release() } catch (_: Throwable) {}
            try { eglInput?.release() } catch (_: Throwable) {}
            try { if (muxerStarted) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
            try { videoExtractor?.release() } catch (_: Throwable) {}
            try { audioExtractor?.release() } catch (_: Throwable) {}
        }
    }

    private fun createHardwareVideoEncoder(
        width: Int,
        height: Int,
        bitrate: Int,
        fps: Int,
        preferHevc: Boolean,
        onFallback: (Boolean) -> Unit
    ): MediaCodec {
        fun build(mime: String, br: Int): MediaCodec {
            val fmt = MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, br)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 4)
                try {
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                } catch (_: Throwable) {
                }
            }
            return MediaCodec.createEncoderByType(mime).apply {
                configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        }
        if (preferHevc) {
            try {
                onFallback(false)
                return build(MediaFormat.MIMETYPE_VIDEO_HEVC, bitrate)
            } catch (t: Throwable) {
                Log.w(TAG, "HEVC encoder unavailable, falling back to H.264: ${t.message}")
                onFallback(true)
                return build(MediaFormat.MIMETYPE_VIDEO_AVC, (bitrate * 1.25).toInt())
            }
        }
        onFallback(false)
        return build(MediaFormat.MIMETYPE_VIDEO_AVC, bitrate)
    }

    private fun computeTargetSize(srcW: Int, srcH: Int, maxShortEdge: Int): Pair<Int, Int> {
        val shortEdge = min(srcW, srcH)
        val scale = if (shortEdge > maxShortEdge && maxShortEdge > 0) {
            maxShortEdge.toFloat() / shortEdge.toFloat()
        } else {
            1.0f
        }
        val rawW = (srcW * scale).toInt()
        val rawH = (srcH * scale).toInt()
        val alignedW = ((rawW + 8) / 16 * 16).coerceAtLeast(256)
        val alignedH = ((rawH + 8) / 16 * 16).coerceAtLeast(256)
        return alignedW to alignedH
    }

    private fun findTrack(extractor: MediaExtractor, prefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(prefix)) return i
        }
        return null
    }

    private fun mapExtractorFlagsToCodecFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        return flags
    }

    /** EGL14 wrapper around MediaCodec encoder's input Surface. */
    private class EglEncoderSurface(private val surface: Surface) {
        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        init {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) throw RuntimeException("eglGetDisplay failed")
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
                throw RuntimeException("eglInitialize failed")
            }
            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0) || configs[0] == null) {
                throw RuntimeException("eglChooseConfig failed")
            }
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) throw RuntimeException("eglCreateContext failed")
            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface, surfAttribs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) throw RuntimeException("eglCreateWindowSurface failed")
        }

        fun makeCurrent() {
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                throw RuntimeException("eglMakeCurrent failed")
            }
        }

        fun setPresentationTime(nsecs: Long) {
            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, nsecs)
        }

        fun swapBuffers(): Boolean = EGL14.eglSwapBuffers(eglDisplay, eglSurface)

        fun release() {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            surface.release()
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    /**
     * GLES20 OES SurfaceTexture blitter with built-in GPU hardware region mosaic / privacy redaction.
     * Supports up to [MAX_MOSAIC_REGIONS] rectangular regions in upright display coordinates.
     */
    private class DecoderTextureSurface(
        private val rotationDegrees: Int,
        private val mosaicSpec: MosaicSpec?
    ) : SurfaceTexture.OnFrameAvailableListener {
        private val frameSyncObj = Object()
        private var frameAvailable = false
        private val callbackThread = HandlerThread("TranscodeFrameCb").apply { start() }
        private val callbackHandler = Handler(callbackThread.looper)

        private val textureId: Int
        private val surfaceTexture: SurfaceTexture
        val surface: Surface

        private val program: Int
        private val uMvpLoc: Int
        private val uStLoc: Int
        private val aPosLoc: Int
        private val aTexLoc: Int
        private val uMosaicActiveLoc: Int
        private val uMosaicCountLoc: Int
        private val uMosaicModeLoc: Int
        private val uRotationLoc: Int
        private val uMosaicGridLoc: Int
        private val uMosaicRectsLoc: Int

        private val mvpMatrix = FloatArray(16)
        private val stMatrix = FloatArray(16)
        private val vertexBuffer: FloatBuffer
        private val rectUniformArray = FloatArray(MAX_MOSAIC_REGIONS * 4)
        private val regionCount: Int

        init {
            val regions = mosaicSpec?.regions?.take(MAX_MOSAIC_REGIONS).orEmpty()
            regionCount = regions.size
            regions.forEachIndexed { idx, r ->
                rectUniformArray[idx * 4 + 0] = r.left.coerceIn(0f, 1f)
                rectUniformArray[idx * 4 + 1] = r.top.coerceIn(0f, 1f)
                rectUniformArray[idx * 4 + 2] = r.right.coerceIn(0f, 1f)
                rectUniformArray[idx * 4 + 3] = r.bottom.coerceIn(0f, 1f)
            }

            val vertices = floatArrayOf(
                -1.0f, -1.0f, 0f, 0f, 0f,
                1.0f, -1.0f, 0f, 1f, 0f,
                -1.0f, 1.0f, 0f, 0f, 1f,
                1.0f, 1.0f, 0f, 1f, 1f
            )
            vertexBuffer = ByteBuffer.allocateDirect(vertices.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(vertices)
                    position(0)
                }

            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            textureId = textures[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR.toFloat())
            GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR.toFloat())
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val vs = compileShader(
                GLES20.GL_VERTEX_SHADER,
                """
                uniform mat4 uMVPMatrix;
                attribute vec4 aPosition;
                attribute vec4 aTextureCoord;
                varying vec2 vQuadCoord;
                void main() {
                    gl_Position = uMVPMatrix * aPosition;
                    vQuadCoord = aTextureCoord.xy;
                }
                """.trimIndent()
            )
            val fs = compileShader(
                GLES20.GL_FRAGMENT_SHADER,
                """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vQuadCoord;
                uniform mat4 uSTMatrix;
                uniform samplerExternalOES sTexture;
                uniform int uMosaicActive;
                uniform int uMosaicCount;
                uniform int uMosaicMode;
                uniform int uRotation;
                uniform vec2 uMosaicGrid;
                uniform vec4 uMosaicRects[$MAX_MOSAIC_REGIONS];

                void main() {
                    vec2 sampleQuad = vQuadCoord;
                    bool inMask = false;
                    if (uMosaicActive > 0 && uMosaicCount > 0) {
                        float rx = vQuadCoord.x;
                        float ry = 1.0 - vQuadCoord.y;
                        float ux = rx;
                        float uy = ry;
                        if (uRotation == 90) {
                            ux = 1.0 - ry;
                            uy = rx;
                        } else if (uRotation == 180) {
                            ux = 1.0 - rx;
                            uy = 1.0 - ry;
                        } else if (uRotation == 270) {
                            ux = ry;
                            uy = 1.0 - rx;
                        }
                        for (int i = 0; i < $MAX_MOSAIC_REGIONS; i++) {
                            if (i >= uMosaicCount) break;
                            vec4 r = uMosaicRects[i];
                            if (ux >= r.x && ux <= r.z && uy >= r.y && uy <= r.w) {
                                inMask = true;
                                break;
                            }
                        }
                        if (inMask && uMosaicMode == 0) {
                            sampleQuad = (floor(vQuadCoord * uMosaicGrid) + 0.5) / uMosaicGrid;
                        }
                    }
                    if (inMask && uMosaicMode == 1) {
                        gl_FragColor = vec4(0.08, 0.09, 0.11, 1.0);
                    } else {
                        vec2 texUv = (uSTMatrix * vec4(sampleQuad, 0.0, 1.0)).xy;
                        gl_FragColor = texture2D(sTexture, texUv);
                    }
                }
                """.trimIndent()
            )
            program = GLES20.glCreateProgram().also { p ->
                GLES20.glAttachShader(p, vs)
                GLES20.glAttachShader(p, fs)
                GLES20.glLinkProgram(p)
                val status = IntArray(1)
                GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
                if (status[0] != GLES20.GL_TRUE) {
                    throw RuntimeException("GL link failed: ${GLES20.glGetProgramInfoLog(p)}")
                }
            }
            aPosLoc = GLES20.glGetAttribLocation(program, "aPosition")
            aTexLoc = GLES20.glGetAttribLocation(program, "aTextureCoord")
            uMvpLoc = GLES20.glGetUniformLocation(program, "uMVPMatrix")
            uStLoc = GLES20.glGetUniformLocation(program, "uSTMatrix")
            uMosaicActiveLoc = GLES20.glGetUniformLocation(program, "uMosaicActive")
            uMosaicCountLoc = GLES20.glGetUniformLocation(program, "uMosaicCount")
            uMosaicModeLoc = GLES20.glGetUniformLocation(program, "uMosaicMode")
            uRotationLoc = GLES20.glGetUniformLocation(program, "uRotation")
            uMosaicGridLoc = GLES20.glGetUniformLocation(program, "uMosaicGrid")
            uMosaicRectsLoc = GLES20.glGetUniformLocation(program, "uMosaicRects")
            Matrix.setIdentityM(mvpMatrix, 0)

            surfaceTexture = SurfaceTexture(textureId)
            surfaceTexture.setOnFrameAvailableListener(this, callbackHandler)
            surface = Surface(surfaceTexture)
        }

        override fun onFrameAvailable(st: SurfaceTexture) {
            synchronized(frameSyncObj) {
                frameAvailable = true
                frameSyncObj.notifyAll()
            }
        }

        fun awaitNewImage(timeoutMs: Long): Boolean {
            synchronized(frameSyncObj) {
                val deadline = System.currentTimeMillis() + timeoutMs
                while (!frameAvailable) {
                    val remain = deadline - System.currentTimeMillis()
                    if (remain <= 0L) return false
                    frameSyncObj.wait(remain)
                }
                frameAvailable = false
            }
            surfaceTexture.updateTexImage()
            return true
        }

        fun drawImage(viewW: Int, viewH: Int, mosaicActive: Boolean) {
            surfaceTexture.getTransformMatrix(stMatrix)
            GLES20.glViewport(0, 0, viewW, viewH)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

            vertexBuffer.position(0)
            GLES20.glVertexAttribPointer(aPosLoc, 3, GLES20.GL_FLOAT, false, 20, vertexBuffer)
            GLES20.glEnableVertexAttribArray(aPosLoc)

            vertexBuffer.position(3)
            GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 20, vertexBuffer)
            GLES20.glEnableVertexAttribArray(aTexLoc)

            GLES20.glUniformMatrix4fv(uMvpLoc, 1, false, mvpMatrix, 0)
            GLES20.glUniformMatrix4fv(uStLoc, 1, false, stMatrix, 0)

            val active = if (mosaicActive && regionCount > 0) 1 else 0
            GLES20.glUniform1i(uMosaicActiveLoc, active)
            GLES20.glUniform1i(uMosaicCountLoc, regionCount)
            GLES20.glUniform1i(uMosaicModeLoc, if (mosaicSpec?.solidBlockMode == true) 1 else 0)
            GLES20.glUniform1i(uRotationLoc, ((rotationDegrees % 360) + 360) % 360)

            val density = (mosaicSpec?.blockDensity ?: 36).coerceIn(14, 72).toFloat()
            val aspect = if (viewW > 0 && viewH > 0) viewH.toFloat() / viewW.toFloat() else 1f
            val gx = if (aspect >= 1f) density else density / aspect
            val gy = if (aspect >= 1f) density * aspect else density
            GLES20.glUniform2f(uMosaicGridLoc, gx, gy)
            if (regionCount > 0) {
                GLES20.glUniform4fv(uMosaicRectsLoc, MAX_MOSAIC_REGIONS, rectUniformArray, 0)
            }

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glFinish()
        }

        fun release() {
            try { surface.release() } catch (_: Throwable) {}
            try { surfaceTexture.release() } catch (_: Throwable) {}
            try { callbackThread.quitSafely() } catch (_: Throwable) {}
        }

        private fun compileShader(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] != GLES20.GL_TRUE) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw RuntimeException("GL shader compile failed: $log")
            }
            return shader
        }
    }
}
