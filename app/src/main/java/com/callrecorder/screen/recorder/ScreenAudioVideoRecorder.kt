package com.callrecorder.screen.recorder

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Surface
import java.io.File
import java.io.FileInputStream
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

data class RecordResultStats(
    val hasAudioTrack: Boolean,
    val videoFramesWritten: Int,
    val audioFramesWritten: Int,
    val audioPcmBytesRead: Long,
    val replayMode: Boolean,
    val replayCommitted: Boolean,
    val segments: List<File>
)

/**
 * Hardware H.264 screen recorder with optional real-time AAC audio track (from Shizuku PCM16 pipe).
 *
 * Supports two recording strategies:
 * 1. Normal mode ([replaySegmentDir] == null): writes directly into [outputFile].
 * 2. Replay Buffer mode ([replaySegmentDir] != null): writes seamless 30s rolling MP4 segments,
 *    automatically pruning segments older than [replayWindowMinutes] until [commitReplay] is called.
 *    Once [commitReplay] is called, pruning stops and all retained past segments + subsequent recording
 *    are kept for lossless concatenation via [com.callrecorder.screen.mux.Mp4Concatenator].
 */
class ScreenAudioVideoRecorder(
    private val mediaProjection: MediaProjection,
    private val outputFile: File,
    private val width: Int,
    private val height: Int,
    private val dpi: Int,
    private val videoBitrate: Int = 4_500_000,
    private val fps: Int = 30,
    private val useHevc: Boolean = false,
    private val keyFrameIntervalSec: Int = 2,
    private val audioPipeReadFd: ParcelFileDescriptor? = null,
    private val audioSampleRate: Int = 16000,
    private val replaySegmentDir: File? = null,
    private val replayWindowMinutes: Int = 10,
    private val existingVirtualDisplay: VirtualDisplay? = null
) {

    companion object {
        private const val TAG = "ScreenAVRecorder"
        private const val AUDIO_BITRATE = 64_000
        private const val REPLAY_SEGMENT_DURATION_MS = 30_000L
    }

    private val isReplayMode: Boolean = replaySegmentDir != null
    private val maxHistoricalSegments: Int = ceil((replayWindowMinutes * 60.0) / 30.0).toInt().coerceAtLeast(1)

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val replayCommitted = AtomicBoolean(false)
    private val muxerLock = Any()

    @Volatile
    private var pauseStartNs = 0L
    @Volatile
    private var totalPausedNs = 0L

    private var videoCodec: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var muxer: MediaMuxer? = null

    private var cachedVideoFormat: MediaFormat? = null
    private var cachedAudioFormat: MediaFormat? = null
    private var activeSegmentFile: File? = null
    private var segmentSeq = 0
    private val completedSegments = ArrayDeque<File>()

    @Volatile
    private var videoTrackIndex = -1
    @Volatile
    private var audioTrackIndex = -1
    @Volatile
    private var muxerStarted = false
    @Volatile
    private var expectAudio = audioPipeReadFd != null
    @Volatile
    private var segmentStartTimeNs = 0L
    @Volatile
    private var segmentAudioBasePtsUs = -1L
    @Volatile
    private var lastSegmentVideoPtsUs = -1L
    @Volatile
    private var lastSegmentAudioPtsUs = -1L

    private val videoFramesWritten = AtomicInteger(0)
    private val audioFramesWritten = AtomicInteger(0)
    @Volatile
    private var audioPcmBytesRead = 0L

    private var videoThread: Thread? = null
    private var audioInputThread: Thread? = null
    private var audioOutputThread: Thread? = null

    fun commitReplay() {
        replayCommitted.set(true)
        Log.i(TAG, "Replay buffer committed! Keeping ${completedSegments.size} completed segments + active recording.")
    }

    fun isReplayCommitted(): Boolean = replayCommitted.get()

    fun isPaused(): Boolean = paused.get()

    fun pause() {
        if (!running.get()) return
        if (paused.compareAndSet(false, true)) {
            pauseStartNs = System.nanoTime()
            Log.i(TAG, "Recorder paused")
        }
    }

    fun resume() {
        if (!running.get()) return
        if (paused.compareAndSet(true, false)) {
            val delta = (System.nanoTime() - pauseStartNs).coerceAtLeast(0L)
            synchronized(muxerLock) {
                totalPausedNs += delta
            }
            try {
                videoCodec?.setParameters(Bundle().apply {
                    putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                })
            } catch (_: Throwable) {
            }
            Log.i(TAG, "Recorder resumed (paused ${delta / 1_000_000L}ms)")
        }
    }

    fun start() {
        if (isReplayMode && replaySegmentDir != null) {
            replaySegmentDir.mkdirs()
            replaySegmentDir.listFiles()?.forEach { it.delete() }
            activeSegmentFile = nextSegmentFile()
        } else {
            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()
            activeSegmentFile = outputFile
        }

        val evenW = (width / 2) * 2
        val evenH = (height / 2) * 2
        val iFrameSec = keyFrameIntervalSec.coerceIn(1, 5)

        fun createVideoCodec(mime: String): MediaCodec {
            val fmt = MediaFormat.createVideoFormat(mime, evenW, evenH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, videoBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameSec)
                try {
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                } catch (_: Throwable) {
                }
            }
            return MediaCodec.createEncoderByType(mime).apply {
                configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        }

        val vCodec = if (useHevc) {
            try {
                createVideoCodec(MediaFormat.MIMETYPE_VIDEO_HEVC).also {
                    Log.i(TAG, "Using hardware HEVC (H.265) encoder: ${evenW}x${evenH} @ ${fps}fps, ${videoBitrate / 1000}kbps")
                }
            } catch (hevcErr: Throwable) {
                Log.w(TAG, "HEVC encoder unavailable, falling back to H.264: ${hevcErr.message}")
                createVideoCodec(MediaFormat.MIMETYPE_VIDEO_AVC)
            }
        } else {
            createVideoCodec(MediaFormat.MIMETYPE_VIDEO_AVC)
        }
        val surface = vCodec.createInputSurface()
        vCodec.start()

        val aCodec = if (expectAudio) {
            try {
                val aFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, audioSampleRate, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                }
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    start()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Audio encoder init failed, falling back to video-only", t)
                expectAudio = false
                null
            }
        } else null

        val m = MediaMuxer(activeSegmentFile!!.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        val vd = if (existingVirtualDisplay != null) {
            existingVirtualDisplay.resize(evenW, evenH, dpi)
            existingVirtualDisplay.surface = surface
            existingVirtualDisplay
        } else {
            mediaProjection.createVirtualDisplay(
                "CallScreenRecorderDisplay",
                evenW,
                evenH,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                null
            )
        }

        videoCodec = vCodec
        audioCodec = aCodec
        inputSurface = surface
        virtualDisplay = vd
        muxer = m
        running.set(true)

        videoThread = Thread({ drainVideoLoop(vCodec) }, "VideoDrainThread").also { it.start() }

        if (expectAudio && aCodec != null && audioPipeReadFd != null) {
            audioInputThread = Thread({ feedAudioLoop(aCodec, audioPipeReadFd) }, "AudioFeedThread").also { it.start() }
            audioOutputThread = Thread({ drainAudioLoop(aCodec) }, "AudioDrainThread").also { it.start() }
        }
    }

    fun stop(): RecordResultStats {
        if (!running.getAndSet(false)) {
            return RecordResultStats(
                hasAudioTrack = audioTrackIndex >= 0 && audioFramesWritten.get() > 0,
                videoFramesWritten = videoFramesWritten.get(),
                audioFramesWritten = audioFramesWritten.get(),
                audioPcmBytesRead = audioPcmBytesRead,
                replayMode = isReplayMode,
                replayCommitted = replayCommitted.get(),
                segments = completedSegments.toList()
            )
        }

        try {
            audioPipeReadFd?.close()
        } catch (_: Throwable) {
        }

        try {
            videoCodec?.signalEndOfInputStream()
        } catch (_: Throwable) {
        }

        try {
            audioInputThread?.join(1500)
        } catch (_: Throwable) {
        }
        try {
            audioOutputThread?.join(1500)
        } catch (_: Throwable) {
        }
        try {
            videoThread?.join(2000)
        } catch (_: Throwable) {
        }

        try {
            if (existingVirtualDisplay != null) {
                // Keep persistent VirtualDisplay alive across calls on Android 14/15; just detach surface
                existingVirtualDisplay.surface = null
            } else {
                virtualDisplay?.release()
            }
        } catch (_: Throwable) {
        }
        try {
            inputSurface?.release()
        } catch (_: Throwable) {
        }
        try {
            videoCodec?.stop()
            videoCodec?.release()
        } catch (_: Throwable) {
        }
        try {
            audioCodec?.stop()
            audioCodec?.release()
        } catch (_: Throwable) {
        }

        val finalSegments = mutableListOf<File>()
        synchronized(muxerLock) {
            closeCurrentMuxerLocked(addToCompleted = isReplayMode)
            if (isReplayMode) {
                finalSegments.addAll(completedSegments)
            } else {
                activeSegmentFile?.let { finalSegments.add(it) }
            }
        }

        val stats = RecordResultStats(
            hasAudioTrack = (cachedAudioFormat != null || audioTrackIndex >= 0) && audioFramesWritten.get() > 0,
            videoFramesWritten = videoFramesWritten.get(),
            audioFramesWritten = audioFramesWritten.get(),
            audioPcmBytesRead = audioPcmBytesRead,
            replayMode = isReplayMode,
            replayCommitted = replayCommitted.get(),
            segments = finalSegments
        )
        Log.i(TAG, "Recording stopped: $stats")
        return stats
    }

    private fun nextSegmentFile(): File {
        segmentSeq++
        return File(replaySegmentDir!!, String.format("seg_%04d.mp4", segmentSeq))
    }

    private fun closeCurrentMuxerLocked(addToCompleted: Boolean) {
        val m = muxer
        muxer = null
        val wasStarted = muxerStarted
        muxerStarted = false
        videoTrackIndex = -1
        audioTrackIndex = -1

        if (m != null) {
            try {
                if (wasStarted) m.stop()
            } catch (t: Throwable) {
                Log.w(TAG, "muxer.stop warning: ${t.message}")
            }
            try {
                m.release()
            } catch (_: Throwable) {
            }
        }

        val cur = activeSegmentFile
        if (addToCompleted && wasStarted && cur != null && cur.exists() && cur.length() > 1024) {
            completedSegments.addLast(cur)
            if (!replayCommitted.get()) {
                while (completedSegments.size > maxHistoricalSegments) {
                    val dropped = completedSegments.removeFirst()
                    dropped.delete()
                }
            }
        }
    }

    private fun rotateSegmentIfNeededLocked(isKeyFrame: Boolean) {
        if (!isReplayMode || !muxerStarted || !isKeyFrame) return
        val elapsedMs = (System.nanoTime() - segmentStartTimeNs) / 1_000_000L
        if (elapsedMs < REPLAY_SEGMENT_DURATION_MS) return

        val vFmt = cachedVideoFormat ?: return
        val aFmt = cachedAudioFormat

        closeCurrentMuxerLocked(addToCompleted = true)

        val nextFile = nextSegmentFile()
        activeSegmentFile = nextFile
        try {
            val newMuxer = MediaMuxer(nextFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            videoTrackIndex = newMuxer.addTrack(vFmt)
            audioTrackIndex = if (aFmt != null) newMuxer.addTrack(aFmt) else -1
            newMuxer.start()
            muxer = newMuxer
            muxerStarted = true
            segmentStartTimeNs = System.nanoTime()
            totalPausedNs = 0L
            segmentAudioBasePtsUs = -1L
            lastSegmentVideoPtsUs = -1L
            lastSegmentAudioPtsUs = -1L
            Log.i(TAG, "Rotated replay segment -> ${nextFile.name} (retained=${completedSegments.size}, committed=${replayCommitted.get()})")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to rotate replay segment", t)
        }
    }

    private fun tryStartMuxerLocked() {
        if (muxerStarted) return
        val ready = if (expectAudio) {
            videoTrackIndex >= 0 && audioTrackIndex >= 0
        } else {
            videoTrackIndex >= 0
        }
        if (ready) {
            muxer?.start()
            segmentStartTimeNs = System.nanoTime()
            totalPausedNs = 0L
            segmentAudioBasePtsUs = -1L
            lastSegmentVideoPtsUs = -1L
            lastSegmentAudioPtsUs = -1L
            muxerStarted = true
            Log.i(TAG, "MediaMuxer started (video=$videoTrackIndex, audio=$audioTrackIndex, replay=$isReplayMode)")
        }
    }

    private fun drainVideoLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        val formatWaitDeadline = System.currentTimeMillis() + 5000L

        while (true) {
            val outIdx = try {
                codec.dequeueOutputBuffer(info, 20_000)
            } catch (_: Throwable) {
                break
            }

            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(muxerLock) {
                    cachedVideoFormat = codec.outputFormat
                    if (videoTrackIndex < 0) {
                        videoTrackIndex = muxer?.addTrack(codec.outputFormat) ?: -1
                        tryStartMuxerLocked()
                    }
                }
            } else if (outIdx >= 0) {
                val encodedData = codec.getOutputBuffer(outIdx)
                val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                val isKeyFrame = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                if (encodedData != null && info.size > 0 && !isConfig) {
                    if (!muxerStarted && expectAudio && videoTrackIndex >= 0 && System.currentTimeMillis() > formatWaitDeadline) {
                        synchronized(muxerLock) {
                            if (!muxerStarted) {
                                Log.w(TAG, "Audio format timeout (5s); starting muxer video-only")
                                expectAudio = false
                                tryStartMuxerLocked()
                            }
                        }
                    }
                    synchronized(muxerLock) {
                        if (muxerStarted && videoTrackIndex >= 0 && !paused.get()) {
                            rotateSegmentIfNeededLocked(isKeyFrame)
                            var pts = ((System.nanoTime() - segmentStartTimeNs - totalPausedNs) / 1000L).coerceAtLeast(0L)
                            if (pts <= lastSegmentVideoPtsUs) pts = lastSegmentVideoPtsUs + 1000L
                            lastSegmentVideoPtsUs = pts
                            info.presentationTimeUs = pts
                            encodedData.position(info.offset)
                            encodedData.limit(info.offset + info.size)
                            muxer?.writeSampleData(videoTrackIndex, encodedData, info)
                            videoFramesWritten.incrementAndGet()
                        }
                    }
                }
                codec.releaseOutputBuffer(outIdx, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break
                }
            } else if (!running.get() && outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                Thread.sleep(10)
            }
        }
    }

    private fun feedAudioLoop(codec: MediaCodec, readFd: ParcelFileDescriptor) {
        val tempBuf = ByteArray(2048)
        var totalSamples = 0L
        var lastAudioInPtsUs = -1L
        val audioWallStartNs = System.nanoTime()
        try {
            FileInputStream(readFd.fileDescriptor).use { fis ->
                while (running.get()) {
                    val read = fis.read(tempBuf)
                    if (read <= 0) break
                    if (paused.get()) continue
                    audioPcmBytesRead += read

                    var offset = 0
                    while (offset < read && running.get()) {
                        val inIdx = try {
                            codec.dequeueInputBuffer(20_000)
                        } catch (_: Throwable) {
                            -1
                        }
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx) ?: continue
                            inBuf.clear()
                            val chunk = minOf(inBuf.remaining(), read - offset)
                            inBuf.put(tempBuf, offset, chunk)
                            val samplePtsUs = (totalSamples * 1_000_000L) / audioSampleRate
                            val wallPtsUs = ((System.nanoTime() - audioWallStartNs - totalPausedNs) / 1000L).coerceAtLeast(0L)
                            // Re-anchor smoothly if sample PTS lags wall clock by > 250ms (e.g. after reopen)
                            var ptsUs = if (wallPtsUs - samplePtsUs > 250_000L) {
                                totalSamples = (wallPtsUs * audioSampleRate) / 1_000_000L
                                wallPtsUs
                            } else {
                                samplePtsUs
                            }
                            if (ptsUs <= lastAudioInPtsUs) ptsUs = lastAudioInPtsUs + 1000L
                            lastAudioInPtsUs = ptsUs
                            totalSamples += chunk / 2
                            codec.queueInputBuffer(inIdx, 0, chunk, ptsUs, 0)
                            offset += chunk
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            if (running.get()) {
                Log.w(TAG, "Audio pipe read ended: ${t.message}")
            }
        } finally {
            try {
                val inIdx = codec.dequeueInputBuffer(50_000)
                if (inIdx >= 0) {
                    val ptsUs = maxOf(lastAudioInPtsUs + 1000L, (totalSamples * 1_000_000L) / audioSampleRate)
                    codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun drainAudioLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()

        while (true) {
            val outIdx = try {
                codec.dequeueOutputBuffer(info, 20_000)
            } catch (_: Throwable) {
                break
            }

            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(muxerLock) {
                    cachedAudioFormat = codec.outputFormat
                    if (audioTrackIndex < 0 && !muxerStarted) {
                        audioTrackIndex = muxer?.addTrack(codec.outputFormat) ?: -1
                        tryStartMuxerLocked()
                    }
                }
            } else if (outIdx >= 0) {
                val encodedData = codec.getOutputBuffer(outIdx)
                val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                if (encodedData != null && info.size > 0 && !isConfig) {
                    synchronized(muxerLock) {
                        if (muxerStarted && audioTrackIndex >= 0) {
                            if (segmentAudioBasePtsUs < 0) segmentAudioBasePtsUs = info.presentationTimeUs
                            var pts = (info.presentationTimeUs - segmentAudioBasePtsUs).coerceAtLeast(0L)
                            if (pts <= lastSegmentAudioPtsUs) pts = lastSegmentAudioPtsUs + 1000L
                            lastSegmentAudioPtsUs = pts
                            info.presentationTimeUs = pts
                            encodedData.position(info.offset)
                            encodedData.limit(info.offset + info.size)
                            muxer?.writeSampleData(audioTrackIndex, encodedData, info)
                            audioFramesWritten.incrementAndGet()
                        }
                    }
                }
                codec.releaseOutputBuffer(outIdx, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break
                }
            } else if (!running.get()) {
                break
            }
        }
    }
}
