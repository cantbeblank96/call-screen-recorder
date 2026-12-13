package com.callrecorder.screen.probe

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Runs under `adb shell app_process` (UID 2000, com.android.shell — identical to Shizuku UserService)
 * to probe which Android AudioSources and AudioPolicy loopback mixes capture real non-silent audio
 * during an active WeChat voice call.
 */
object AudioProbeMain {

    private const val SAMPLE_RATE = 16000
    private const val RECORD_MS = 2500L
    private const val OUT_DIR = "/data/local/tmp/audio_probe"

    @JvmStatic
    fun main(args: Array<String>) {
        val dryRun = args.contains("--dry-run")
        val durationMs = if (dryRun) 500L else RECORD_MS

        println("=== CallScreenRecorder Audio Probe ===")
        println("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        println("UID: ${android.os.Process.myUid()}, DryRun: $dryRun")

        val outDir = File(OUT_DIR)
        outDir.mkdirs()

        val shellContext = createShellContext()
        println("ShellContext: pkg=${shellContext?.packageName}")

        val audioManager = shellContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audioManager != null) {
            println("AudioManager mode=${audioManager.mode}, speaker=${audioManager.isSpeakerphoneOn}, musicActive=${audioManager.isMusicActive}")
            try {
                val activeRecs = audioManager.activeRecordingConfigurations
                println("Active recordings count: ${activeRecs.size}")
                activeRecs.forEachIndexed { i, cfg ->
                    println("  rec[$i]: source=${cfg.clientAudioSource}, silenced=${cfg.isClientSilenced}, fmt=${cfg.format}")
                }
            } catch (t: Throwable) {
                println("Active recordings query failed: ${t.message}")
            }
            try {
                val activePlays = audioManager.activePlaybackConfigurations
                println("Active playbacks count: ${activePlays.size}")
                activePlays.forEachIndexed { i, cfg ->
                    println("  play[$i]: usage=${cfg.audioAttributes.usage}, contentType=${cfg.audioAttributes.contentType}")
                }
            } catch (t: Throwable) {
                println("Active playbacks query failed: ${t.message}")
            }
        }

        val sources = listOf(
            "VOICE_CALL" to MediaRecorder.AudioSource.VOICE_CALL,
            "VOICE_DOWNLINK" to MediaRecorder.AudioSource.VOICE_DOWNLINK,
            "VOICE_UPLINK" to MediaRecorder.AudioSource.VOICE_UPLINK,
            "REMOTE_SUBMIX" to MediaRecorder.AudioSource.REMOTE_SUBMIX,
            "VOICE_COMMUNICATION" to MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            "VOICE_RECOGNITION" to MediaRecorder.AudioSource.VOICE_RECOGNITION,
            "MIC" to MediaRecorder.AudioSource.MIC,
            "CAMCORDER" to MediaRecorder.AudioSource.CAMCORDER,
            "UNPROCESSED" to MediaRecorder.AudioSource.UNPROCESSED
        )

        println("\n--- Part 1: Direct AudioSource Probe ---")
        for ((name, sourceId) in sources) {
            probeDirectSource(shellContext, name, sourceId, durationMs, outDir)
        }

        println("\n--- Part 2: AudioPolicy LOOP_BACK | RENDER Probe ---")
        if (shellContext != null && audioManager != null) {
            probeAudioPolicy(
                shellContext,
                audioManager,
                "POLICY_VOIP_ONLY",
                intArrayOf(AudioAttributes.USAGE_VOICE_COMMUNICATION),
                durationMs,
                outDir
            )
            probeAudioPolicy(
                shellContext,
                audioManager,
                "POLICY_VOIP_AND_MEDIA",
                intArrayOf(
                    AudioAttributes.USAGE_VOICE_COMMUNICATION,
                    AudioAttributes.USAGE_MEDIA,
                    AudioAttributes.USAGE_UNKNOWN
                ),
                durationMs,
                outDir
            )
        } else {
            println("Skipped AudioPolicy probe: no shellContext/audioManager")
        }

        println("\n=== Probe Finished. WAV files saved under $OUT_DIR ===")
        kotlin.system.exitProcess(0)
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi")
    private fun createShellContext(): Context? {
        return try {
            if (Looper.getMainLooper() == null) {
                @Suppress("DEPRECATION")
                Looper.prepareMainLooper()
            }
            val atClass = Class.forName("android.app.ActivityThread")
            val systemMain = atClass.getMethod("systemMain")
            val activityThread = systemMain.invoke(null)

            // Fill mBoundApplication with com.android.shell (same technique as scrcpy Workarounds)
            try {
                val appInfo = android.content.pm.ApplicationInfo().apply {
                    packageName = "com.android.shell"
                }
                val appBindDataClass = Class.forName("android.app.ActivityThread\$AppBindData")
                val appBindDataCtor = appBindDataClass.getDeclaredConstructor().apply { isAccessible = true }
                val appBindData = appBindDataCtor.newInstance()
                appBindDataClass.getDeclaredField("appInfo").apply { isAccessible = true }.set(appBindData, appInfo)
                appBindDataClass.getDeclaredField("processName").apply { isAccessible = true }.set(appBindData, "com.android.shell")
                atClass.getDeclaredField("mBoundApplication").apply { isAccessible = true }.set(activityThread, appBindData)
            } catch (t: Throwable) {
                println("fillAppInfo warning: ${t.message}")
            }

            val getSystemContext = atClass.getMethod("getSystemContext")
            val sysCtx = getSystemContext.invoke(activityThread) as Context
            val shellCtx = sysCtx.createPackageContext("com.android.shell", Context.CONTEXT_IGNORE_SECURITY)

            // Fix mOpPackageName and mAttributionSource on ContextImpl (Android 12+)
            val ctxImplClass = Class.forName("android.app.ContextImpl")
            try {
                ctxImplClass.getDeclaredField("mOpPackageName").apply { isAccessible = true }.set(shellCtx, "com.android.shell")
            } catch (t: Throwable) {
                println("set mOpPackageName warning: ${t.message}")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    val attrSource = android.content.AttributionSource.Builder(android.os.Process.myUid())
                        .setPackageName("com.android.shell")
                        .build()
                    ctxImplClass.getDeclaredField("mAttributionSource").apply { isAccessible = true }.set(shellCtx, attrSource)
                } catch (t: Throwable) {
                    println("set mAttributionSource warning: ${t.message}")
                }
            }
            shellCtx
        } catch (t: Throwable) {
            println("createShellContext error: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun probeDirectSource(
        shellContext: Context?,
        name: String,
        sourceId: Int,
        durationMs: Long,
        outDir: File
    ) {
        var recorder: AudioRecord? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)

            val builder = AudioRecord.Builder()
                .setAudioSource(sourceId)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && shellContext != null) {
                builder.setContext(shellContext)
            }

            recorder = builder.build()
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                println("[$name ($sourceId)] INIT_FAILED (state=${recorder.state})")
                return
            }

            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                println("[$name ($sourceId)] START_FAILED (recState=${recorder.recordingState})")
                return
            }

            val pcm = capturePcm(recorder, durationMs)
            val stats = analyzePcm(pcm)
            val wavFile = File(outDir, "${name.lowercase()}.wav")
            writeWav(wavFile, pcm, SAMPLE_RATE, 1)
            println("[$name ($sourceId)] OK | bytes=${pcm.size} | nonZero=${"%.1f".format(stats.nonZeroPct)}% | peak=${stats.peak} | rmsDb=${"%.1f".format(stats.rmsDb)} dB | file=${wavFile.name}")
        } catch (t: Throwable) {
            println("[$name ($sourceId)] ERROR: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            try {
                recorder?.stop()
            } catch (_: Throwable) {
            }
            try {
                recorder?.release()
            } catch (_: Throwable) {
            }
        }
    }

    @SuppressLint("PrivateApi")
    private fun probeAudioPolicy(
        shellContext: Context,
        audioManager: AudioManager,
        label: String,
        usages: IntArray,
        durationMs: Long,
        outDir: File
    ) {
        var registeredPolicy: Any? = null
        var recorder: AudioRecord? = null
        try {
            val ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
            val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
            val mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
            val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
            val policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
            val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")

            val ruleMatchAttrUsage = ruleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
            val routeLoopBack = mixClass.getField("ROUTE_FLAG_LOOP_BACK").getInt(null)
            val routeRender = mixClass.getField("ROUTE_FLAG_RENDER").getInt(null)

            val ruleBuilder = ruleBuilderClass.getConstructor().newInstance()
            val addRuleMethod = ruleBuilderClass.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType)
            for (u in usages) {
                val attrs = AudioAttributes.Builder().setUsage(u).build()
                addRuleMethod.invoke(ruleBuilder, attrs, ruleMatchAttrUsage)
            }
            val rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder)

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            val mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule)
            mixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
            mixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType)
                .invoke(mixBuilder, routeLoopBack or routeRender)
            val mix = mixBuilderClass.getMethod("build").invoke(mixBuilder)

            val policyBuilder = policyBuilderClass.getConstructor(Context::class.java).newInstance(shellContext)
            policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix)
            val policy = policyBuilderClass.getMethod("build").invoke(policyBuilder)

            val regMethod = AudioManager::class.java.getMethod("registerAudioPolicy", policyClass)
            val res = regMethod.invoke(audioManager, policy) as Int
            if (res != 0) {
                println("[$label] registerAudioPolicy failed: code=$res")
                return
            }
            registeredPolicy = policy

            val createRecMethod = policyClass.getMethod("createAudioRecordSink", mixClass)
            recorder = createRecMethod.invoke(policy, mix) as AudioRecord
            recorder.startRecording()

            val pcm = capturePcm(recorder, durationMs)
            val stats = analyzePcm(pcm)
            val wavFile = File(outDir, "${label.lowercase()}.wav")
            writeWav(wavFile, pcm, SAMPLE_RATE, 1)
            println("[$label] OK | bytes=${pcm.size} | nonZero=${"%.1f".format(stats.nonZeroPct)}% | peak=${stats.peak} | rmsDb=${"%.1f".format(stats.rmsDb)} dB | file=${wavFile.name}")
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            println("[$label] ERROR: ${cause.javaClass.simpleName}: ${cause.message}")
        } finally {
            try {
                recorder?.stop()
            } catch (_: Throwable) {
            }
            try {
                recorder?.release()
            } catch (_: Throwable) {
            }
            if (registeredPolicy != null) {
                try {
                    val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
                    val unregMethod = AudioManager::class.java.getMethod("unregisterAudioPolicy", policyClass)
                    unregMethod.invoke(audioManager, registeredPolicy)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun capturePcm(recorder: AudioRecord, durationMs: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1600) // 50ms at 16kHz 16-bit mono
        val endTime = System.currentTimeMillis() + durationMs
        while (System.currentTimeMillis() < endTime) {
            val n = recorder.read(buf, 0, buf.size, AudioRecord.READ_NON_BLOCKING)
            if (n > 0) {
                out.write(buf, 0, n)
            } else if (n < 0) {
                break
            } else {
                Thread.sleep(10)
            }
        }
        return out.toByteArray()
    }

    private data class PcmStats(val peak: Int, val rmsDb: Double, val nonZeroPct: Double)

    private fun analyzePcm(pcm: ByteArray): PcmStats {
        if (pcm.size < 2) return PcmStats(0, -120.0, 0.0)
        val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val count = pcm.size / 2
        var peak = 0
        var sumSq = 0.0
        var nonZero = 0
        for (i in 0 until count) {
            val sample = bb.short.toInt()
            val a = abs(sample)
            if (a > peak) peak = a
            if (a > 2) nonZero++
            sumSq += sample.toDouble() * sample.toDouble()
        }
        val rms = sqrt(sumSq / count)
        val rmsDb = if (rms > 0.0) 20.0 * log10(rms / 32768.0) else -120.0
        val nonZeroPct = nonZero * 100.0 / count
        return PcmStats(peak, rmsDb, nonZeroPct)
    }

    private fun writeWav(file: File, pcm: ByteArray, sampleRate: Int, channels: Int) {
        val byteRate = sampleRate * channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + pcm.size)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort((channels * 2).toShort())
            putShort(16)
            put("data".toByteArray())
            putInt(pcm.size)
        }.array()
        FileOutputStream(file).use {
            it.write(header)
            it.write(pcm)
        }
    }
}
