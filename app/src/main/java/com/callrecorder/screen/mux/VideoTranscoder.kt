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
        title = "高效压缩 · H.265 (HEVC) 720P",
        subtitle = "体积通常缩小 65%~80%，清晰省空间（长期存档推荐）",
        suffix = "_H265",
        isAudioOnly = false,
        useHevc = true,
        maxShortEdge = 720,
        videoBitrate = 1_400_000,
        targetFps = 15
    ),
    AVC_720P_COMPAT(
        id = "avc_720p",
        title = "兼容压缩 · H.264 720P",
        subtitle = "体积缩小 55%~70%，全平台/微信/电脑 100% 兼容",
        suffix = "_720p",
        isAudioOnly = false,
        useHevc = false,
        maxShortEdge = 720,
        videoBitrate = 1_800_000,
        targetFps = 20
    ),
    AVC_540P_WECHAT(
        id = "avc_540p",
        title = "极速小体积 · H.264 540P",
        subtitle = "体积缩小 80%+，方便通过微信/QQ 直接分享",
        suffix = "_540p",
        isAudioOnly = false,
        useHevc = false,
        maxShortEdge = 540,
        videoBitrate = 900_000,
        targetFps = 15
    ),
    AUDIO_ONLY_M4A(
        id = "audio_m4a",
        title = "提取纯语音音频 · M4A (AAC 无损直出)",
        subtitle = "秒级完成，保留原通话音质，1 小时仅约 25 MB",
        suffix = "_Audio",
        isAudioOnly = true,
        useHevc = false,
        maxShortEdge = 0,
        videoBitrate = 0,
        targetFps = 0
    )
}

data class TranscodeResult(
    val ok: Boolean,
    val outputFile: File? = null,
    val actualCodecLabel: String = "",
    val outputSizeBytes: Long = 0L,
    val error: String = ""
)

/**
 * Pure-Android hardware MediaCodec + EGL14/GLES20 video compressor / format converter
 * and zero-reencode M4A audio extractor (zero FFmpeg bloat).
 */
object VideoTranscoder {

    private const val TAG = "VideoTranscoder"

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
            transcodeVideoMp4(context, inputUri, outputFile, preset, isCancelled, onProgress)
        }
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
                ?: return TranscodeResult(false, error = "该视频不含音频轨，无法提取纯语音")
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
                if (isCancelled()) {
                    return TranscodeResult(false, error = "已取消")
                }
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
                TranscodeResult(false, error = "导出音频文件为空")
            } else {
                TranscodeResult(true, outputFile = outputFile, actualCodecLabel = "M4A / AAC", outputSizeBytes = len)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "extractAudioM4a failed", t)
            outputFile.delete()
            TranscodeResult(false, error = t.message ?: "提取音频失败")
        } finally {
            try {
                if (muxerStarted) muxer?.stop()
            } catch (_: Throwable) {
            }
            try {
                muxer?.release()
            } catch (_: Throwable) {
            }
            try {
                extractor?.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun transcodeVideoMp4(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        preset: TranscodePreset,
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
                ?: return TranscodeResult(false, error = "未找到视频轨")
            val inVideoFormat = videoExtractor.getTrackFormat(vTrackIdx)
            val inMime = inVideoFormat.getString(MediaFormat.KEY_MIME)
                ?: return TranscodeResult(false, error = "无法识别视频编码格式")
            val srcW = inVideoFormat.getInteger(MediaFormat.KEY_WIDTH)
            val srcH = inVideoFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = if (inVideoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                inVideoFormat.getInteger(MediaFormat.KEY_ROTATION)
            } else 0
            val durationUs = if (inVideoFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inVideoFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            } else 1L
            videoExtractor.selectTrack(vTrackIdx)

            // Separate extractor for lossless audio track remuxing
            var inAudioFormat: MediaFormat? = null
            val tmpAudioExt = MediaExtractor().apply { setDataSource(context, inputUri, null) }
            val aTrackIdx = findTrack(tmpAudioExt, "audio/")
            if (aTrackIdx != null) {
                inAudioFormat = tmpAudioExt.getTrackFormat(aTrackIdx)
                tmpAudioExt.selectTrack(aTrackIdx)
                audioExtractor = tmpAudioExt
            } else {
                tmpAudioExt.release()
            }

            // Compute target dimensions preserving aspect ratio, aligned to 16px, never upscaling
            val (outW, outH) = computeTargetSize(srcW, srcH, preset.maxShortEdge)

            var actualCodecLabel = if (preset.useHevc) "H.265 (HEVC)" else "H.264 (AVC)"
            encoder = createHardwareVideoEncoder(outW, outH, preset.videoBitrate, preset.targetFps, preset.useHevc) { fellBack ->
                if (fellBack) actualCodecLabel = "H.264 (AVC·回落)"
            }
            val encoderInputSurface = encoder.createInputSurface()
            encoder.start()

            eglInput = EglEncoderSurface(encoderInputSurface).apply { makeCurrent() }
            glOutput = DecoderTextureSurface()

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

            val minFrameIntervalUs = if (preset.targetFps > 0) (1_000_000L / preset.targetFps) else 0L
            var lastRenderedPtsUs = -1L
            var lastVideoWrittenPtsUs = 0L
            var lastPct = -1

            while (!encoderDone) {
                if (isCancelled()) {
                    outputFile.delete()
                    return TranscodeResult(false, error = "已取消")
                }

                // 1. Feed video extractor -> decoder
                if (!videoExtractorDone) {
                    val inIdx = decoder.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        val sampleSize = if (inBuf != null) videoExtractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            videoExtractorDone = true
                        } else {
                            val pts = videoExtractor.sampleTime.coerceAtLeast(0L)
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            videoExtractor.advance()
                        }
                    }
                }

                // 2. Drain decoder -> EGL Surface -> encoder
                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 5_000L)
                    if (outIdx >= 0) {
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val hasData = decInfo.size > 0
                        val ptsUs = decInfo.presentationTimeUs
                        val shouldRender = hasData && (
                            lastRenderedPtsUs < 0L ||
                                minFrameIntervalUs <= 0L ||
                                (ptsUs - lastRenderedPtsUs) >= (minFrameIntervalUs * 85L / 100L)
                            )

                        decoder.releaseOutputBuffer(outIdx, shouldRender)
                        if (shouldRender) {
                            if (glOutput.awaitNewImage(2_000L)) {
                                glOutput.drawImage(outW, outH)
                                eglInput.setPresentationTime(ptsUs * 1_000L)
                                eglInput.swapBuffers()
                                lastRenderedPtsUs = ptsUs
                            }
                        }
                        if (isEos) {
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

                                val pct = ((encInfo.presentationTimeUs * 96L) / durationUs).toInt().coerceIn(0, 96)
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

                // 4. Interleave lossless audio samples up to current video PTS
                if (muxerStarted && !audioDone && audioExtractor != null && muxAudioTrack >= 0) {
                    while (!audioDone) {
                        val aPts = audioExtractor.sampleTime
                        if (aPts < 0L) {
                            audioDone = true
                            break
                        }
                        if (!encoderDone && aPts > lastVideoWrittenPtsUs + 500_000L) {
                            break
                        }
                        val aSize = audioExtractor.readSampleData(audioBuf, 0)
                        if (aSize < 0) {
                            audioDone = true
                            break
                        }
                        audioInfo.offset = 0
                        audioInfo.size = aSize
                        audioInfo.presentationTimeUs = aPts.coerceAtLeast(0L)
                        audioInfo.flags = mapExtractorFlagsToCodecFlags(audioExtractor.sampleFlags)
                        muxer.writeSampleData(muxAudioTrack, audioBuf, audioInfo)
                        audioExtractor.advance()
                    }
                }
            }

            // Flush any trailing audio samples after video EOS
            if (muxerStarted && !audioDone && audioExtractor != null && muxAudioTrack >= 0) {
                while (true) {
                    val aSize = audioExtractor.readSampleData(audioBuf, 0)
                    if (aSize < 0) break
                    audioInfo.offset = 0
                    audioInfo.size = aSize
                    audioInfo.presentationTimeUs = audioExtractor.sampleTime.coerceAtLeast(0L)
                    audioInfo.flags = mapExtractorFlagsToCodecFlags(audioExtractor.sampleFlags)
                    muxer.writeSampleData(muxAudioTrack, audioBuf, audioInfo)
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
                TranscodeResult(false, error = "压缩输出文件为空")
            } else {
                TranscodeResult(
                    ok = true,
                    outputFile = outputFile,
                    actualCodecLabel = "$actualCodecLabel · ${outW}x${outH}",
                    outputSizeBytes = len
                )
            }
        } catch (t: Throwable) {
            Log.e(TAG, "transcodeVideoMp4 failed", t)
            outputFile.delete()
            TranscodeResult(false, error = t.message ?: "视频压缩失败")
        } finally {
            try {
                decoder?.stop()
                decoder?.release()
            } catch (_: Throwable) {
            }
            try {
                encoder?.stop()
                encoder?.release()
            } catch (_: Throwable) {
            }
            try {
                glOutput?.release()
            } catch (_: Throwable) {
            }
            try {
                eglInput?.release()
            } catch (_: Throwable) {
            }
            try {
                if (muxerStarted) muxer?.stop()
            } catch (_: Throwable) {
            }
            try {
                muxer?.release()
            } catch (_: Throwable) {
            }
            try {
                videoExtractor?.release()
            } catch (_: Throwable) {
            }
            try {
                audioExtractor?.release()
            } catch (_: Throwable) {
            }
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

    /** GLES20 OES SurfaceTexture blitter receiving hardware decoder frames. */
    private class DecoderTextureSurface : SurfaceTexture.OnFrameAvailableListener {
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
        private val mvpMatrix = FloatArray(16)
        private val stMatrix = FloatArray(16)
        private val vertexBuffer: FloatBuffer

        init {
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
                uniform mat4 uSTMatrix;
                attribute vec4 aPosition;
                attribute vec4 aTextureCoord;
                varying vec2 vTextureCoord;
                void main() {
                    gl_Position = uMVPMatrix * aPosition;
                    vTextureCoord = (uSTMatrix * aTextureCoord).xy;
                }
                """.trimIndent()
            )
            val fs = compileShader(
                GLES20.GL_FRAGMENT_SHADER,
                """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vTextureCoord;
                uniform samplerExternalOES sTexture;
                void main() {
                    gl_FragColor = texture2D(sTexture, vTextureCoord);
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

        fun drawImage(viewW: Int, viewH: Int) {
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

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glFinish()
        }

        fun release() {
            try {
                surface.release()
            } catch (_: Throwable) {
            }
            try {
                surfaceTexture.release()
            } catch (_: Throwable) {
            }
            try {
                callbackThread.quitSafely()
            } catch (_: Throwable) {
            }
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
