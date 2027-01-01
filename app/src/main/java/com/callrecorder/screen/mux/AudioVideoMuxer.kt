package com.callrecorder.screen.mux

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.util.Log
import com.callrecorder.screen.i18n.tr
import java.io.File
import java.nio.ByteBuffer

/**
 * Merges a silent H.264 MP4 screen recording with an external call audio file (from File or Uri).
 *
 * - Fast path (lossless stream copy): used when input audio is AAC (e.g. .m4a from Huawei/Honor/Xiaomi/OPPO/vivo).
 * - Fallback path (transcode to AAC-LC): used when input audio is MP3/WAV/AMR/etc.
 *
 * [audioOffsetMs]:
 *   > 0 means audio started BEFORE video, so we skip [audioOffsetMs] from the beginning of the audio.
 *   < 0 means audio started AFTER video, so audio is shifted later by |-audioOffsetMs| in the output MP4.
 */
object AudioVideoMuxer {

    private const val TAG = "AudioVideoMuxer"

    fun mux(
        context: Context,
        videoFile: File,
        audioUri: Uri,
        outputFile: File,
        audioOffsetMs: Long = 0L
    ): Result<File> {
        return runCatching {
            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()

            val videoExtractor = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
            val audioExtractor = MediaExtractor().apply { setDataSource(context, audioUri, null) }

            try {
                val videoTrackIdx = findTrack(videoExtractor, "video/")
                    ?: error(context.tr("视频文件中未找到视频轨", "No video track found in video file", "影片檔案中未找到視訊軌"))
                val audioTrackIdx = findTrack(audioExtractor, "audio/")
                    ?: error(context.tr("音频文件中未找到音频轨", "No audio track found in audio file", "音訊檔案中未找到音訊軌"))

                val videoFormat = videoExtractor.getTrackFormat(videoTrackIdx)
                val audioFormat = audioExtractor.getTrackFormat(audioTrackIdx)
                val audioMime = audioFormat.getString(MediaFormat.KEY_MIME) ?: ""

                videoExtractor.selectTrack(videoTrackIdx)
                audioExtractor.selectTrack(audioTrackIdx)

                if (audioMime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true)) {
                    muxDirectCopy(videoExtractor, videoFormat, audioExtractor, audioFormat, outputFile, audioOffsetMs)
                } else {
                    muxTranscodeAudioToAac(context, videoExtractor, videoFormat, audioExtractor, audioFormat, outputFile, audioOffsetMs)
                }
                outputFile
            } finally {
                try {
                    videoExtractor.release()
                } catch (_: Throwable) {
                }
                try {
                    audioExtractor.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun muxDirectCopy(
        videoExtractor: MediaExtractor,
        videoFormat: MediaFormat,
        audioExtractor: MediaExtractor,
        audioFormat: MediaFormat,
        outputFile: File,
        audioOffsetMs: Long
    ) {
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val outVideoTrack = muxer.addTrack(videoFormat)
            val outAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()

            val buf = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()

            // 1. Copy video samples and measure total video duration
            var firstVideoPts = -1L
            var maxVideoPts = 0L
            while (true) {
                buf.clear()
                val size = videoExtractor.readSampleData(buf, 0)
                if (size < 0) break
                val rawPts = videoExtractor.sampleTime
                if (firstVideoPts < 0) firstVideoPts = rawPts
                val normPts = (rawPts - firstVideoPts).coerceAtLeast(0L)
                if (normPts > maxVideoPts) maxVideoPts = normPts

                info.offset = 0
                info.size = size
                info.presentationTimeUs = normPts
                info.flags = mapExtractorFlags(videoExtractor.sampleFlags)
                muxer.writeSampleData(outVideoTrack, buf, info)
                videoExtractor.advance()
            }

            // 2. Copy audio samples aligned with audioOffsetMs
            val trimHeadUs = if (audioOffsetMs > 0) audioOffsetMs * 1000L else 0L
            val delayUs = if (audioOffsetMs < 0) -audioOffsetMs * 1000L else 0L

            if (trimHeadUs > 0) {
                audioExtractor.seekTo(trimHeadUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            var firstAudioPts = -1L
            var lastAudioPts = -1L
            val maxAllowedAudioPts = maxVideoPts + 500_000L // small margin
            while (true) {
                buf.clear()
                val size = audioExtractor.readSampleData(buf, 0)
                if (size < 0) break
                val rawPts = audioExtractor.sampleTime
                if (rawPts < trimHeadUs) {
                    audioExtractor.advance()
                    continue
                }
                if (firstAudioPts < 0) firstAudioPts = rawPts
                var outPts = (rawPts - firstAudioPts) + delayUs
                if (outPts > maxAllowedAudioPts) break
                if (outPts <= lastAudioPts) outPts = lastAudioPts + 1000L
                lastAudioPts = outPts

                info.offset = 0
                info.size = size
                info.presentationTimeUs = outPts
                info.flags = mapExtractorFlags(audioExtractor.sampleFlags)
                muxer.writeSampleData(outAudioTrack, buf, info)
                audioExtractor.advance()
            }
            muxer.stop()
        } finally {
            try {
                muxer.release()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Decodes arbitrary audio format (MP3/WAV/AMR) to PCM and encodes to AAC-LC while copying H.264 video.
     */
    private fun muxTranscodeAudioToAac(
        context: Context,
        videoExtractor: MediaExtractor,
        videoFormat: MediaFormat,
        audioExtractor: MediaExtractor,
        inAudioFormat: MediaFormat,
        outputFile: File,
        audioOffsetMs: Long
    ) {
        val inMime = inAudioFormat.getString(MediaFormat.KEY_MIME)
            ?: error(context.tr("未知音频 MIME", "Unknown audio MIME type", "未知音訊 MIME"))
        val sampleRate = if (inAudioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            inAudioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else 44100
        val channels = if (inAudioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            inAudioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else 1

        val decoder = MediaCodec.createDecoderByType(inMime).apply {
            configure(inAudioFormat, null, null, 0)
            start()
        }
        val aacOutFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(aacOutFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }

        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        val outVideoTrack = muxer.addTrack(videoFormat)
        var outAudioTrack = -1

        try {
            val trimHeadUs = if (audioOffsetMs > 0) audioOffsetMs * 1000L else 0L
            val delayUs = if (audioOffsetMs < 0) -audioOffsetMs * 1000L else 0L
            if (trimHeadUs > 0) {
                audioExtractor.seekTo(trimHeadUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            // Estimate video duration so we know when to stop transcoding
            val videoDurUs = if (videoFormat.containsKey(MediaFormat.KEY_DURATION)) {
                videoFormat.getLong(MediaFormat.KEY_DURATION)
            } else 3_600_000_000L

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decoderDone = false
            var encoderDone = false
            var firstPcmPts = -1L
            var lastEncPts = -1L
            var videoCopied = false

            while (!encoderDone) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = audioExtractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, audioExtractor.sampleTime, 0)
                            audioExtractor.advance()
                        }
                    }
                }

                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 10_000)
                    if (outIdx >= 0) {
                        val pcmBuf = decoder.getOutputBuffer(outIdx)
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (pcmBuf != null && decInfo.size > 0 && decInfo.presentationTimeUs >= trimHeadUs) {
                            if (firstPcmPts < 0) firstPcmPts = decInfo.presentationTimeUs
                            val outPts = (decInfo.presentationTimeUs - firstPcmPts) + delayUs
                            if (outPts <= videoDurUs + 500_000L) {
                                val encInIdx = encoder.dequeueInputBuffer(50_000)
                                if (encInIdx >= 0) {
                                    val encInBuf = encoder.getInputBuffer(encInIdx)!!
                                    encInBuf.clear()
                                    pcmBuf.position(decInfo.offset)
                                    val copyLen = minOf(decInfo.size, encInBuf.remaining())
                                    pcmBuf.limit(decInfo.offset + copyLen)
                                    encInBuf.put(pcmBuf)
                                    encoder.queueInputBuffer(encInIdx, 0, copyLen, outPts, 0)
                                }
                            } else {
                                inputDone = true
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if (isEos) {
                            decoderDone = true
                            val encInIdx = encoder.dequeueInputBuffer(50_000)
                            if (encInIdx >= 0) {
                                encoder.queueInputBuffer(encInIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            }
                        }
                    }
                }

                val encOutIdx = encoder.dequeueOutputBuffer(encInfo, 10_000)
                if (encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        outAudioTrack = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                        if (!videoCopied) {
                            copyVideoOnly(videoExtractor, muxer, outVideoTrack)
                            videoCopied = true
                        }
                    }
                } else if (encOutIdx >= 0) {
                    val encBuf = encoder.getOutputBuffer(encOutIdx)
                    val isConfig = (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (encBuf != null && encInfo.size > 0 && !isConfig && muxerStarted && outAudioTrack >= 0) {
                        var pts = encInfo.presentationTimeUs
                        if (pts <= lastEncPts) pts = lastEncPts + 1000L
                        lastEncPts = pts
                        encInfo.presentationTimeUs = pts
                        encBuf.position(encInfo.offset)
                        encBuf.limit(encInfo.offset + encInfo.size)
                        muxer.writeSampleData(outAudioTrack, encBuf, encInfo)
                    }
                    encoder.releaseOutputBuffer(encOutIdx, false)
                    if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        encoderDone = true
                    }
                }
            }

            if (muxerStarted) muxer.stop()
        } catch (t: Throwable) {
            Log.e(TAG, "Transcode mux failed", t)
            throw t
        } finally {
            try {
                decoder.stop(); decoder.release()
            } catch (_: Throwable) {
            }
            try {
                encoder.stop(); encoder.release()
            } catch (_: Throwable) {
            }
            try {
                muxer.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun copyVideoOnly(videoExtractor: MediaExtractor, muxer: MediaMuxer, outVideoTrack: Int) {
        val buf = ByteBuffer.allocate(512 * 1024)
        val info = MediaCodec.BufferInfo()
        var firstPts = -1L
        while (true) {
            buf.clear()
            val size = videoExtractor.readSampleData(buf, 0)
            if (size < 0) break
            val rawPts = videoExtractor.sampleTime
            if (firstPts < 0) firstPts = rawPts
            info.offset = 0
            info.size = size
            info.presentationTimeUs = (rawPts - firstPts).coerceAtLeast(0L)
            info.flags = mapExtractorFlags(videoExtractor.sampleFlags)
            muxer.writeSampleData(outVideoTrack, buf, info)
            videoExtractor.advance()
        }
    }

    private fun findTrack(extractor: MediaExtractor, mimePrefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(mimePrefix)) return i
        }
        return null
    }

    private fun mapExtractorFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        return flags
    }
}
