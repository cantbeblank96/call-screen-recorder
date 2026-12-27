package com.callrecorder.screen.shizuku

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.annotation.Keep
import com.callrecorder.screen.IOverlayActionCallback
import com.callrecorder.screen.IShizukuAudioService
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.system.exitProcess

/**
 * Shizuku UserService running in privileged shell process (UID 2000).
 * Captures PCM16 mono audio and streams it through a ParcelFileDescriptor pipe to the host app.
 *
 * Includes:
 * - ParcelFileDescriptor.dup() ownership protection across Binder transaction boundaries
 * - Automatic AudioRecord re-open if AudioManager transitions into MODE_IN_COMMUNICATION or
 *   Android silences the stream when a WeChat call starts after screen recording already began
 * - Live byte counter & peak telemetry
 */
@Keep
class ShizukuAudioService : IShizukuAudioService.Stub() {

    private val running = AtomicBoolean(false)
    private val lastPeak = AtomicInteger(0)
    private val bytesWritten = AtomicLong(0L)
    @Volatile
    private var lastStatus: String = "IDLE"
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var activeRecorder: AudioRecord? = null
    @Volatile
    private var activePfd: ParcelFileDescriptor? = null

    private val excludedOverlay = PrivilegedFloatingOverlay()

    @SuppressLint("MissingPermission")
    override fun startCapture(
        writeFd: ParcelFileDescriptor?,
        audioSource: Int,
        sampleRate: Int,
        gain: Float
    ): Int {
        if (writeFd == null) {
            lastStatus = "writeFd is null"
            return -1
        }
        stopCapture()

        // Duplicate fd so this service owns an independent handle after Binder returns
        val ownedPfd = try {
            writeFd.dup()
        } catch (t: Throwable) {
            lastStatus = "dup writeFd failed: ${t.message}"
            return -1
        }

        val shellContext = ShellContextHelper.createShellContext()
        val initialRec = openAudioRecord(shellContext, audioSource, sampleRate)
        if (initialRec == null) {
            safeClose(ownedPfd)
            return -2
        }

        activeRecorder = initialRec
        activePfd = ownedPfd
        running.set(true)
        lastPeak.set(0)
        bytesWritten.set(0L)
        lastStatus = "RECORDING src=$audioSource rate=$sampleRate uid=${Process.myUid()}"

        val audioManager = shellContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val clampedGain = gain.coerceIn(0.5f, 5.0f)

        workerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val buffer = ByteArray(1600) // 50ms at 16kHz PCM16 mono
            val silenceChunk = ByteArray(1600)
            var lastMode = audioManager?.mode ?: AudioManager.MODE_NORMAL
            var consecutiveZeroReads = 0
            var everProducedAudio = false
            var reopenCooldownUntil = 0L

            try {
                FileOutputStream(ownedPfd.fileDescriptor).use { fos ->
                    while (running.get()) {
                        val rec = activeRecorder ?: break
                        val read = rec.read(buffer, 0, buffer.size)
                        if (read > 0) {
                            val peak = processGainAndPeak(buffer, read, clampedGain)
                            lastPeak.set(peak)
                            fos.write(buffer, 0, read)
                            bytesWritten.addAndGet(read.toLong())

                            if (peak == 0) {
                                consecutiveZeroReads++
                            } else {
                                consecutiveZeroReads = 0
                                everProducedAudio = true
                            }

                            // Detect entering VoIP/cellular call mode or sustained dead-zero silencing
                            // (avoid reopening during normal 1.5s mid-call speech pauses!)
                            val now = System.currentTimeMillis()
                            val curMode = audioManager?.mode ?: lastMode
                            val modeChangedToCall = (curMode != lastMode &&
                                (curMode == AudioManager.MODE_IN_COMMUNICATION || curMode == AudioManager.MODE_IN_CALL))
                            lastMode = curMode

                            val deadZeroThreshold = if (everProducedAudio) 240 else 40 // ~12s mid-call vs ~2s initial
                            val shouldReopen = now > reopenCooldownUntil &&
                                (modeChangedToCall || consecutiveZeroReads >= deadZeroThreshold)

                            if (shouldReopen && running.get()) {
                                reopenCooldownUntil = now + 12_000L
                                consecutiveZeroReads = 0
                                lastStatus = "REOPENING src=$audioSource mode=$curMode"
                                val reopenStart = System.currentTimeMillis()
                                releaseRecorder(rec)
                                activeRecorder = null
                                Thread.sleep(150)
                                val reopened = openAudioRecord(shellContext, audioSource, sampleRate)
                                if (reopened != null) {
                                    // Pad silence frames equal to reopen gap so audio stream stays A/V synced
                                    val gapMs = (System.currentTimeMillis() - reopenStart).coerceIn(0L, 600L)
                                    val gapBytes = ((gapMs * sampleRate * 2L) / 1000L).toInt() and 0xFFFFFFFE.toInt()
                                    var left = gapBytes
                                    while (left > 0 && running.get()) {
                                        val w = minOf(left, silenceChunk.size)
                                        fos.write(silenceChunk, 0, w)
                                        bytesWritten.addAndGet(w.toLong())
                                        left -= w
                                    }
                                    activeRecorder = reopened
                                    lastStatus = "RECORDING(reopened) src=$audioSource mode=$curMode"
                                } else {
                                    break
                                }
                            }
                        } else if (read < 0) {
                            lastStatus = "AudioRecord.read err=$read"
                            break
                        }
                    }
                    fos.flush()
                }
            } catch (t: Throwable) {
                if (running.get()) {
                    lastStatus = "Pipe write stopped: ${t.message}"
                }
            } finally {
                running.set(false)
                cleanupResources()
            }
        }, "ShizukuAudioCapture").also { it.start() }

        return 0
    }

    @SuppressLint("MissingPermission")
    private fun openAudioRecord(shellContext: Context?, audioSource: Int, sampleRate: Int): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(sampleRate / 10 * 2)

        val recorder = try {
            val builder = AudioRecord.Builder()
                .setAudioSource(audioSource)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 4)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && shellContext != null) {
                builder.setContext(shellContext)
            }
            builder.build()
        } catch (t: Throwable) {
            lastStatus = "AudioRecord build failed: ${t.message}"
            return null
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            lastStatus = "AudioRecord init failed (state=${recorder.state})"
            recorder.release()
            return null
        }

        try {
            recorder.startRecording()
        } catch (t: Throwable) {
            lastStatus = "startRecording exception: ${t.message}"
            recorder.release()
            return null
        }

        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            lastStatus = "startRecording failed (recState=${recorder.recordingState})"
            recorder.release()
            return null
        }
        return recorder
    }

    override fun stopCapture() {
        running.set(false)
        try {
            activeRecorder?.stop()
        } catch (_: Throwable) {
        }
        try {
            workerThread?.join(1000)
        } catch (_: Throwable) {
        }
        workerThread = null
        cleanupResources()
        lastStatus = "STOPPED (written=${bytesWritten.get()}B)"
    }

    override fun getLastPeak(): Int = lastPeak.get()

    override fun getServiceUid(): Int = Process.myUid()

    override fun getLastStatus(): String = lastStatus

    override fun getBytesWritten(): Long = bytesWritten.get()

    override fun getAudioMode(): Int {
        return try {
            val ctx = ShellContextHelper.createShellContext()
            val am = ctx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.mode ?: AudioManager.MODE_NORMAL
        } catch (_: Throwable) {
            AudioManager.MODE_NORMAL
        }
    }

    @Suppress("DEPRECATION")
    override fun isCallActive(weChatOnly: Boolean): Boolean {
        return try {
            val ctx = ShellContextHelper.createShellContext() ?: return false
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false

            val mode = am.mode
            val inCommMode = mode == AudioManager.MODE_IN_COMMUNICATION ||
                (!weChatOnly && mode == AudioManager.MODE_IN_CALL)

            val hasVoipPlayback = try {
                am.activePlaybackConfigurations.any {
                    val u = it.audioAttributes.usage
                    u == AudioAttributes.USAGE_VOICE_COMMUNICATION ||
                        u == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING
                }
            } catch (_: Throwable) {
                false
            }

            val hasVoipRecording = try {
                am.activeRecordingConfigurations.any {
                    val src = it.clientAudioSource
                    src == MediaRecorder.AudioSource.VOICE_COMMUNICATION ||
                        (!weChatOnly && src == MediaRecorder.AudioSource.VOICE_CALL)
                }
            } catch (_: Throwable) {
                false
            }

            if (!inCommMode && !hasVoipPlayback && !hasVoipRecording) return false
            if (!weChatOnly) return true

            // Primary ground truth on Honor/Huawei/Android 12+: inspect `dumpsys audio`
            // Mode owner & active recording clients (works even when answered via floating banner or lockscreen!)
            val audioDumpVerdict = checkWeChatAudioOwnerViaDumpsys()
            if (audioDumpVerdict != null) return audioDumpVerdict

            // Fallback: ActivityManager top tasks / foreground service process
            val actMgr = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (actMgr != null) {
                try {
                    val tasks = actMgr.getRunningTasks(5)
                    if (tasks.any { it.topActivity?.packageName == "com.tencent.mm" || it.baseActivity?.packageName == "com.tencent.mm" }) {
                        return true
                    }
                } catch (_: Throwable) {
                }
                try {
                    val procs = actMgr.runningAppProcesses
                    if (procs != null && procs.any {
                            it.processName.startsWith("com.tencent.mm") &&
                                it.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
                        }
                    ) {
                        return true
                    }
                } catch (_: Throwable) {
                }
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Queries `dumpsys audio` from UID 2000 shell to identify the exact package owning
     * MODE_IN_COMMUNICATION or active VOICE_COMMUNICATION recording.
     * Returns true if com.tencent.mm owns it, false if another explicit package owns it,
     * or null if inconclusive (falling back to ActivityManager).
     */
    private fun checkWeChatAudioOwnerViaDumpsys(): Boolean? {
        return try {
            val proc = ProcessBuilder("dumpsys", "audio")
                .redirectErrorStream(true)
                .start()
            val text = proc.inputStream.bufferedReader().use { reader ->
                val sb = StringBuilder()
                var lines = 0
                while (lines < 520) {
                    val line = reader.readLine() ?: break
                    sb.append(line).append('\n')
                    lines++
                }
                sb.toString()
            }
            try { proc.destroy() } catch (_: Throwable) {}

            // 1. Check "Mode owner:" block (most authoritative on Android 11-15 / MagicUI)
            val ownerIdx = text.indexOf("- Mode owner:")
            if (ownerIdx >= 0) {
                val snippet = text.substring(ownerIdx, minOf(text.length, ownerIdx + 240))
                val stackIdx = snippet.indexOf("- Mode owner stack:")
                val ownerBlock = if (stackIdx > 0) snippet.substring(0, stackIdx) else snippet
                if (ownerBlock.contains("com.tencent.mm")) return true
                // If an explicit non-WeChat package owns MODE_IN_COMMUNICATION, respect weChatOnly=true
                val hasExplicitOther = Regex("package=([a-zA-Z0-9_.]+)").find(ownerBlock)?.groupValues?.getOrNull(1)
                if (!hasExplicitOther.isNullOrBlank() && hasExplicitOther != "com.tencent.mm") {
                    return false
                }
            }

            // 2. Check active RecordingActivityMonitor clients block for com.tencent.mm
            val recIdx = text.indexOf("RecordActivityMonitor")
                .takeIf { it >= 0 } ?: text.indexOf("RecordingActivityMonitor")
            if (recIdx >= 0) {
                val recBlock = text.substring(recIdx, minOf(text.length, recIdx + 1200))
                if (recBlock.contains("com.tencent.mm") && recBlock.contains("VOICE_COMMUNICATION")) {
                    return true
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    override fun showExcludedOverlay(isReplayUncommitted: Boolean, callback: IOverlayActionCallback?): Boolean {
        return excludedOverlay.show(isReplayUncommitted, callback)
    }

    override fun updateExcludedOverlay(label: String?, audioPeak: Int, isReplayUncommitted: Boolean, isPaused: Boolean) {
        excludedOverlay.update(label ?: "00:00", audioPeak, isReplayUncommitted, isPaused)
    }

    override fun hideExcludedOverlay() {
        excludedOverlay.hide()
    }

    override fun destroy() {
        excludedOverlay.hide()
        stopCapture()
        exitProcess(0)
    }

    private fun releaseRecorder(rec: AudioRecord?) {
        if (rec == null) return
        try {
            rec.stop()
        } catch (_: Throwable) {
        }
        try {
            rec.release()
        } catch (_: Throwable) {
        }
    }

    private fun cleanupResources() {
        val rec = activeRecorder
        activeRecorder = null
        releaseRecorder(rec)
        val pfd = activePfd
        activePfd = null
        safeClose(pfd)
    }

    private fun safeClose(pfd: ParcelFileDescriptor?) {
        try {
            pfd?.close()
        } catch (_: Throwable) {
        }
    }

    private fun processGainAndPeak(buf: ByteArray, length: Int, gain: Float): Int {
        var peak = 0
        val applyGain = abs(gain - 1.0f) > 0.01f
        var i = 0
        while (i + 1 < length) {
            val lo = buf[i].toInt() and 0xFF
            val hi = buf[i + 1].toInt()
            var sample = (hi shl 8) or lo
            if (applyGain) {
                sample = (sample * gain).roundToInt().coerceIn(-32768, 32767)
                buf[i] = (sample and 0xFF).toByte()
                buf[i + 1] = ((sample shr 8) and 0xFF).toByte()
            }
            val a = abs(sample)
            if (a > peak) peak = a
            i += 2
        }
        return peak
    }
}
