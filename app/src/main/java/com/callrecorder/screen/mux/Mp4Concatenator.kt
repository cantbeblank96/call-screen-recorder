package com.callrecorder.screen.mux

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.callrecorder.screen.i18n.L10n
import java.io.File
import java.nio.ByteBuffer

/**
 * Losslessly concatenates multiple MP4 segments recorded with identical H.264/AAC codec formats
 * (used by Replay Buffer rolling segments) into a single continuous MP4 without re-encoding.
 */
object Mp4Concatenator {

    fun concat(segments: List<File>, outputFile: File, context: Context? = null): Result<File> {
        return runCatching {
            val validSegments = segments.filter { it.exists() && it.length() > 1024 }
            require(validSegments.isNotEmpty()) {
                context?.let { L10n.t(it, "没有可拼接的有效录制片段", "No valid recording segments to merge", "沒有可拼接的有效錄製片段") }
                    ?: "No valid recording segments to merge"
            }

            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()

            if (validSegments.size == 1) {
                validSegments.first().copyTo(outputFile, overwrite = true)
                return@runCatching outputFile
            }

            // Probe track formats from the first valid segment
            var videoFormat: MediaFormat? = null
            var audioFormat: MediaFormat? = null
            val firstEx = MediaExtractor().apply { setDataSource(validSegments.first().absolutePath) }
            try {
                for (i in 0 until firstEx.trackCount) {
                    val fmt = firstEx.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/") && videoFormat == null) videoFormat = fmt
                    if (mime.startsWith("audio/") && audioFormat == null) audioFormat = fmt
                }
            } finally {
                firstEx.release()
            }

            require(videoFormat != null) {
                context?.let { L10n.t(it, "首段视频中未找到视频轨", "No video track found in first segment", "首段影片中未找到視訊軌") }
                    ?: "No video track found in first segment"
            }

            val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val outVideoTrack = muxer.addTrack(videoFormat!!)
                val outAudioTrack = audioFormat?.let { muxer.addTrack(it) } ?: -1
                muxer.start()

                val buffer = ByteBuffer.allocate(512 * 1024)
                val info = MediaCodec.BufferInfo()

                var globalVideoBaseUs = 0L
                var globalAudioBaseUs = 0L
                var lastWrittenVideoPts = -1L
                var lastWrittenAudioPts = -1L

                for (seg in validSegments) {
                    val ex = MediaExtractor()
                    try {
                        ex.setDataSource(seg.absolutePath)
                        var segVTrack = -1
                        var segATrack = -1
                        for (i in 0 until ex.trackCount) {
                            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                            if (mime.startsWith("video/") && segVTrack < 0) segVTrack = i
                            if (mime.startsWith("audio/") && segATrack < 0) segATrack = i
                        }

                        var segMaxVideoPts = 0L
                        var segMaxAudioPts = 0L

                        // Copy video track of this segment
                        if (segVTrack >= 0) {
                            ex.selectTrack(segVTrack)
                            var firstPts = -1L
                            while (true) {
                                buffer.clear()
                                val size = ex.readSampleData(buffer, 0)
                                if (size < 0) break
                                val rawPts = ex.sampleTime
                                if (firstPts < 0) firstPts = rawPts
                                val relPts = (rawPts - firstPts).coerceAtLeast(0L)
                                if (relPts > segMaxVideoPts) segMaxVideoPts = relPts

                                var outPts = globalVideoBaseUs + relPts
                                if (outPts <= lastWrittenVideoPts) outPts = lastWrittenVideoPts + 1000L
                                lastWrittenVideoPts = outPts

                                info.offset = 0
                                info.size = size
                                info.presentationTimeUs = outPts
                                info.flags = mapFlags(ex.sampleFlags)
                                muxer.writeSampleData(outVideoTrack, buffer, info)
                                ex.advance()
                            }
                            ex.unselectTrack(segVTrack)
                        }

                        // Copy audio track of this segment
                        if (segATrack >= 0 && outAudioTrack >= 0) {
                            ex.selectTrack(segATrack)
                            var firstPts = -1L
                            while (true) {
                                buffer.clear()
                                val size = ex.readSampleData(buffer, 0)
                                if (size < 0) break
                                val rawPts = ex.sampleTime
                                if (firstPts < 0) firstPts = rawPts
                                val relPts = (rawPts - firstPts).coerceAtLeast(0L)
                                if (relPts > segMaxAudioPts) segMaxAudioPts = relPts

                                var outPts = globalAudioBaseUs + relPts
                                if (outPts <= lastWrittenAudioPts) outPts = lastWrittenAudioPts + 1000L
                                lastWrittenAudioPts = outPts

                                info.offset = 0
                                info.size = size
                                info.presentationTimeUs = outPts
                                info.flags = mapFlags(ex.sampleFlags)
                                muxer.writeSampleData(outAudioTrack, buffer, info)
                                ex.advance()
                            }
                            ex.unselectTrack(segATrack)
                        }

                        // Advance global clock cleanly by the longer track's duration (+1 frame step)
                        val segDurUs = maxOf(segMaxVideoPts, segMaxAudioPts) + 33_333L
                        globalVideoBaseUs += segDurUs
                        globalAudioBaseUs += segDurUs
                    } finally {
                        ex.release()
                    }
                }
                muxer.stop()
                outputFile
            } finally {
                try {
                    muxer.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun mapFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        return flags
    }
}
