package com.callrecorder.screen.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.callrecorder.screen.IOverlayActionCallback
import com.callrecorder.screen.MainActivity
import com.callrecorder.screen.i18n.tr
import com.callrecorder.screen.mux.Mp4Concatenator
import com.callrecorder.screen.mux.PlanACoordinator
import com.callrecorder.screen.shizuku.ShizukuManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Unified foreground service handling:
 * 1. Manual Recording (Plan A / Plan B)
 * 2. Standby Auto-Call Monitoring (Auto Full / Replay Buffer) for WeChat or Any VoIP call
 * 3. Live Replay Buffer commit ("保存前 N 分钟并继续录制")
 */
class ScreenCaptureService : Service() {

    companion object {
        const val ACTION_START_MANUAL = "com.callrecorder.screen.ACTION_START_MANUAL"
        const val ACTION_START_MONITOR = "com.callrecorder.screen.ACTION_START_MONITOR"
        const val ACTION_PAUSE_RECORDING = "com.callrecorder.screen.ACTION_PAUSE_RECORDING"
        const val ACTION_RESUME_RECORDING = "com.callrecorder.screen.ACTION_RESUME_RECORDING"
        const val ACTION_TOGGLE_PAUSE = "com.callrecorder.screen.ACTION_TOGGLE_PAUSE"
        const val ACTION_STOP_RECORDING = "com.callrecorder.screen.ACTION_STOP_RECORDING"
        const val ACTION_STOP_ALL = "com.callrecorder.screen.ACTION_STOP_ALL"
        const val ACTION_COMMIT_REPLAY = "com.callrecorder.screen.ACTION_COMMIT_REPLAY"
        const val ACTION_SAVE_PENDING_REPLAY = "com.callrecorder.screen.ACTION_SAVE_PENDING_REPLAY"
        const val ACTION_DISCARD_PENDING_REPLAY = "com.callrecorder.screen.ACTION_DISCARD_PENDING_REPLAY"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_TRIGGER_MODE = "trigger_mode"
        const val EXTRA_SESSION_ID = "session_id"

        private const val CHANNEL_ID = "call_screen_recorder_channel"
        private const val PROMPT_CHANNEL_ID = "call_screen_recorder_prompt_channel"
        private const val NOTIFICATION_ID = 10086
        private const val REPLAY_PROMPT_NOTIFICATION_ID = 10087
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var monitorJob: Job? = null
    private var timerJob: Job? = null

    private var mediaProjection: MediaProjection? = null
    private var persistentVirtualDisplay: VirtualDisplay? = null
    private var recorder: ScreenAudioVideoRecorder? = null
    private var floatingOverlay: FloatingControlOverlay? = null
    @Volatile
    private var usingPrivilegedOverlay: Boolean = false
    private var replayConfirmOverlay: ReplayConfirmOverlay? = null
    private var currentSessionId: String = ""

    private val overlayActionCallback = object : IOverlayActionCallback.Stub() {
        override fun onCommitReplay() {
            startService(Intent(applicationContext, ScreenCaptureService::class.java).apply {
                action = ACTION_COMMIT_REPLAY
            })
        }

        override fun onPauseResume() {
            startService(Intent(applicationContext, ScreenCaptureService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            })
        }

        override fun onStopRecording() {
            startService(Intent(applicationContext, ScreenCaptureService::class.java).apply {
                action = ACTION_STOP_RECORDING
            })
        }
    }

    @Volatile
    private var isMonitoringActive = false
    @Volatile
    private var isSessionRecording = false
    private var wakeLock: PowerManager.WakeLock? = null

    private fun acquireMonitorWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CallScreenRecorder:CallMonitor").apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L) // up to 12h standby safety cap
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseMonitorWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
    }
    private var activeTriggerMode: TriggerMode = TriggerMode.MANUAL
    private var currentMode: RecordMode = RecordMode.PLAN_B_SHIZUKU_REALTIME
    private var currentOutputFile: File? = null
    private var currentReplayDir: File? = null
    private var startWallTimeMs: Long = 0L
    private var pausedAccumulatedMs: Long = 0L
    private var pauseStartedWallMs: Long = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            scope.launch {
                stopAllInternal(saveOutput = isSessionRecording)
                RecorderStateHolder.update {
                    it.copy(
                        isRecording = false,
                        isMonitoring = false,
                        statusMessage = tr(
                            "录屏授权已由系统结束，如需继续监听请重新开启",
                            "Screen capture permission ended by system. Restart monitoring to continue.",
                            "錄影授權已由系統結束，如需繼續監聽請重新開啟"
                        )
                    )
                }
                stopSelf()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_MANUAL -> handleStartManual(intent)
            ACTION_START_MONITOR -> handleStartMonitor(intent)
            ACTION_PAUSE_RECORDING -> handlePauseResume(pause = true)
            ACTION_RESUME_RECORDING -> handlePauseResume(pause = false)
            ACTION_TOGGLE_PAUSE -> handlePauseResume(pause = recorder?.isPaused() != true)
            ACTION_COMMIT_REPLAY -> handleCommitReplay()
            ACTION_SAVE_PENDING_REPLAY -> handleSavePendingSession(intent.getStringExtra(EXTRA_SESSION_ID))
            ACTION_DISCARD_PENDING_REPLAY -> handleDiscardPendingSession(intent.getStringExtra(EXTRA_SESSION_ID))
            ACTION_STOP_RECORDING -> handleStopRecordingOnly()
            ACTION_STOP_ALL -> handleStopAll()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        dismissReplayPrompts()
        // Move blocking thread joins & Binder IPC off the main thread to prevent ANR
        val recToStop = recorder
        recorder = null
        val vdToRelease = persistentVirtualDisplay
        persistentVirtualDisplay = null
        val projToStop = mediaProjection
        mediaProjection = null
        isMonitoringActive = false
        isSessionRecording = false
        monitorJob?.cancel()
        timerJob?.cancel()
        releaseMonitorWakeLock()
        mainHandler.post {
            floatingOverlay?.hide()
            floatingOverlay = null
        }
        val wasPrivOverlay = usingPrivilegedOverlay
        usingPrivilegedOverlay = false
        Thread({
            try {
                if (wasPrivOverlay && ShizukuManager.isPermissionGranted()) {
                    kotlinx.coroutines.runBlocking {
                        ShizukuManager.getOrBindService(applicationContext)?.hideExcludedOverlay()
                    }
                }
            } catch (_: Throwable) {}
            try { ShizukuManager.unbindService() } catch (_: Throwable) {}
            try { recToStop?.stop() } catch (_: Throwable) {}
            try { vdToRelease?.release() } catch (_: Throwable) {}
            try { projToStop?.unregisterCallback(projectionCallback) } catch (_: Throwable) {}
            try { projToStop?.stop() } catch (_: Throwable) {}
        }, "ServiceTeardownThread").start()
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureForeground(text: String) {
        createNotificationChannel()
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun acquireProjection(intent: Intent): MediaProjection? {
        mediaProjection?.let { return it }
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val resultData = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (resultCode == 0 || resultData == null) return null

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(resultCode, resultData) ?: return null
        proj.registerCallback(projectionCallback, mainHandler)
        mediaProjection = proj
        return proj
    }

    private fun handleStartManual(intent: Intent) {
        if (isSessionRecording) return
        ensureForeground(tr("正在启动录屏...", "Starting screen recording...", "正在啟動錄影..."))

        val proj = acquireProjection(intent)
        if (proj == null) {
            RecorderStateHolder.update {
                it.copy(statusMessage = tr("未获取录屏授权", "Screen recording permission not granted", "未取得錄影授權"))
            }
            stopSelf()
            return
        }

        activeTriggerMode = TriggerMode.MANUAL
        isMonitoringActive = false
        scope.launch {
            val ok = beginRecordingSession(proj, isReplay = false, autoTriggered = false)
            if (!ok && !isMonitoringActive) {
                releaseProjection()
                stopSelf()
            }
        }
    }

    private fun handleStartMonitor(intent: Intent) {
        ensureForeground(tr("正在开启通话自动监听...", "Starting call auto-monitor...", "正在開啟通話自動監聽..."))
        val proj = acquireProjection(intent)
        if (proj == null) {
            RecorderStateHolder.update {
                it.copy(
                    statusMessage = tr(
                        "开启自动监听需要授予录屏权限",
                        "Screen recording permission is required for auto-monitoring",
                        "開啟自動監聽需要授予錄影權限"
                    )
                )
            }
            stopSelf()
            return
        }

        val triggerStr = intent.getStringExtra(EXTRA_TRIGGER_MODE) ?: AppSettings.getTriggerMode(this).name
        activeTriggerMode = runCatching { TriggerMode.valueOf(triggerStr) }.getOrDefault(TriggerMode.REPLAY_BUFFER)
        if (activeTriggerMode == TriggerMode.MANUAL) activeTriggerMode = TriggerMode.AUTO_FULL

        isMonitoringActive = true
        acquireMonitorWakeLock()
        val scopeLabel = if (AppSettings.getAutoCallScope(this) == AutoCallScope.WECHAT_ONLY) {
            tr("微信通话", "WeChat calls", "微信通話")
        } else {
            tr("语音通话", "voice calls", "語音通話")
        }
        val modeDesc = if (activeTriggerMode == TriggerMode.REPLAY_BUFFER) {
            val mins = AppSettings.getReplayMinutes(this)
            tr("回溯 $mins 分钟", "Replay ${mins}m", "回溯 $mins 分鐘")
        } else {
            tr("自动录屏", "Auto Record", "自動錄影")
        }

        val standbyText = tr("等待${scopeLabel} · $modeDesc", "Waiting for $scopeLabel · $modeDesc", "等待${scopeLabel} · $modeDesc")
        RecorderStateHolder.update {
            it.copy(
                isMonitoring = true,
                activeTriggerMode = activeTriggerMode,
                replayWindowMinutes = AppSettings.getReplayMinutes(this),
                statusMessage = standbyText
            )
        }
        updateNotification(standbyText)
        startCallMonitorLoop(proj, standbyText)
    }

    private fun startCallMonitorLoop(projection: MediaProjection, standbyText: String) {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            var activeStreak = 0
            var idleStreak = 0
            var startRetryCount = 0
            var nextRetryAllowedMs = 0L
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

            while (isActive && isMonitoringActive) {
                val weChatOnly = AppSettings.getAutoCallScope(applicationContext) == AutoCallScope.WECHAT_ONLY
                val inCall = checkIsCallActive(audioManager, weChatOnly)

                if (!isSessionRecording) {
                    if (inCall) {
                        activeStreak++
                        val nowMs = System.currentTimeMillis()
                        if (activeStreak >= 2 && nowMs >= nextRetryAllowedMs) { // ~2s debounce to confirm real call
                            idleStreak = 0
                            val isReplay = activeTriggerMode == TriggerMode.REPLAY_BUFFER
                            val ok = beginRecordingSession(projection, isReplay = isReplay, autoTriggered = true)
                            if (ok) {
                                activeStreak = 0
                                startRetryCount = 0
                            } else {
                                startRetryCount++
                                if (startRetryCount <= 3) {
                                    // Transient mic handoff race right as WeChat picks up -> retry in 1.5s
                                    nextRetryAllowedMs = nowMs + 1500L
                                } else {
                                    activeStreak = 0
                                    nextRetryAllowedMs = nowMs + 10_000L
                                    showToast(
                                        tr(
                                            "检测到通话但启动录屏失败，请检查 Shizuku 是否正在运行",
                                            "Call detected, but recording failed to start. Check if Shizuku is running.",
                                            "偵測到通話但啟動錄影失敗，請檢查 Shizuku 是否正在執行"
                                        )
                                    )
                                }
                            }
                        }
                    } else {
                        activeStreak = 0
                        startRetryCount = 0
                    }
                } else {
                    // Once recording started, keep recording while call audio stays active
                    // even if the user minimizes WeChat to browse other apps!
                    val stillInComm = checkIsCallStillOngoing(audioManager)
                    if (!stillInComm) {
                        idleStreak++
                        if (idleStreak >= 3) { // ~3s after call hangup
                            idleStreak = 0
                            activeStreak = 0
                            endRecordingSession(saveOutput = true)
                            if (isMonitoringActive) {
                                updateNotification(standbyText)
                                RecorderStateHolder.update {
                                    it.copy(isMonitoring = true)
                                }
                            }
                        }
                    } else {
                        idleStreak = 0
                    }
                }
                delay(1000L)
            }
        }
    }

    private suspend fun checkIsCallActive(localAudioManager: AudioManager, weChatOnly: Boolean): Boolean {
        if (ShizukuManager.isPermissionGranted()) {
            try {
                val svc = ShizukuManager.getOrBindService(applicationContext)
                if (svc != null) {
                    if (svc.isCallActive(weChatOnly)) return true
                    // If weChatOnly=true and Shizuku explicitly confirmed another app owns the call, do not false-trigger.
                    // For weChatOnly=false, still allow local AudioManager fallback below in case shell context was null.
                    if (weChatOnly) return false
                }
            } catch (_: Throwable) {
            }
        }
        val m = localAudioManager.mode
        if (m == AudioManager.MODE_IN_COMMUNICATION || (!weChatOnly && m == AudioManager.MODE_IN_CALL)) {
            return true
        }
        return try {
            localAudioManager.activePlaybackConfigurations.any {
                val u = it.audioAttributes.usage
                u == AudioAttributes.USAGE_VOICE_COMMUNICATION ||
                    u == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING
            }
        } catch (_: Throwable) {
            false
        }
    }

    private suspend fun checkIsCallStillOngoing(localAudioManager: AudioManager): Boolean {
        val m = localAudioManager.mode
        if (m == AudioManager.MODE_IN_COMMUNICATION || m == AudioManager.MODE_IN_CALL) return true
        val localVoip = try {
            localAudioManager.activePlaybackConfigurations.any {
                val u = it.audioAttributes.usage
                u == AudioAttributes.USAGE_VOICE_COMMUNICATION ||
                    u == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING
            }
        } catch (_: Throwable) {
            false
        }
        if (localVoip) return true
        if (ShizukuManager.isPermissionGranted()) {
            try {
                val svc = ShizukuManager.getOrBindService(applicationContext)
                if (svc != null) {
                    if (svc.isCallActive(false)) return true
                    val sm = svc.audioMode
                    if (sm == AudioManager.MODE_IN_COMMUNICATION || sm == AudioManager.MODE_IN_CALL) return true
                }
            } catch (_: Throwable) {
            }
        }
        return false
    }

    private suspend fun beginRecordingSession(
        projection: MediaProjection,
        isReplay: Boolean,
        autoTriggered: Boolean
    ): Boolean {
        if (isSessionRecording) return true

        currentMode = AppSettings.getRecordMode(applicationContext)
        val audioSource = AppSettings.getAudioSource(applicationContext)
        val audioGain = AppSettings.getAudioGain(applicationContext)
        val quality = AppSettings.getVideoQuality(applicationContext)
        val spaceSaving = AppSettings.isSpaceSavingCallMode(applicationContext)
        val useHevc = AppSettings.getUseHevcEncoder(applicationContext)
        val effectiveShortEdge = if (spaceSaving) 720 else quality.maxShortEdge
        val fps = if (spaceSaving) 15 else AppSettings.getVideoFps(applicationContext)
        val effectiveBitrate = when {
            spaceSaving && useHevc -> 1_400_000
            spaceSaving -> 1_800_000
            useHevc -> (quality.bitrate * 0.65).toInt()
            else -> quality.bitrate
        }
        val effectiveKeyFrameSec = when {
            isReplay -> 2
            spaceSaving -> 4
            else -> 3
        }
        val showFloating = AppSettings.getShowFloating(applicationContext) || isReplay
        val replayMinutes = AppSettings.getReplayMinutes(applicationContext)

        val (recW, recH, dpi) = computeRecordingMetrics(effectiveShortEdge)
        val sampleRate = AudioSourceOptions.byId(audioSource).recommendedSampleRate
        var pipeReadFd: ParcelFileDescriptor? = null

        if (currentMode == RecordMode.PLAN_B_SHIZUKU_REALTIME) {
            val shizukuSvc = ShizukuManager.getOrBindService(applicationContext)
            if (shizukuSvc == null) {
                RecorderStateHolder.update {
                    it.copy(
                        statusMessage = tr(
                            "Shizuku 未运行或未授权，无法启动方案 B 音频采集",
                            "Shizuku is not running or not authorized; cannot start Plan B audio.",
                            "Shizuku 未執行或未授權，無法啟動方案 B 音訊擷取"
                        )
                    )
                }
                return false
            }

            val pipe = ParcelFileDescriptor.createPipe()
            val startRet = try {
                shizukuSvc.startCapture(pipe[1], audioSource, sampleRate, audioGain)
            } catch (_: Throwable) {
                -99
            }
            try {
                pipe[1].close()
            } catch (_: Throwable) {
            }

            if (startRet != 0) {
                try {
                    pipe[0].close()
                } catch (_: Throwable) {
                }
                val detail = try {
                    shizukuSvc.lastStatus
                } catch (_: Throwable) {
                    "code=$startRet"
                }
                RecorderStateHolder.update {
                    it.copy(statusMessage = tr("Shizuku 音频启动失败：$detail", "Shizuku audio failed to start: $detail", "Shizuku 音訊啟動失敗：$detail"))
                }
                return false
            }
            pipeReadFd = pipe[0]
        }

        val sessionId = PendingSessionStore.newSessionId()
        currentSessionId = sessionId
        val sessionDir = PendingSessionStore.createSessionDir(applicationContext, sessionId)
        val targetFile = if (currentMode == RecordMode.PLAN_A_SYSTEM_MUX && !isReplay) {
            File(GallerySaver.getRawVideoDir(applicationContext), GallerySaver.generateFileName("RawVideo"))
        } else {
            File(sessionDir, GallerySaver.generateFileName("ShizukuRec"))
        }
        val replayDir = if (isReplay) sessionDir else null

        currentOutputFile = targetFile
        currentReplayDir = replayDir
        startWallTimeMs = System.currentTimeMillis()
        pausedAccumulatedMs = 0L
        pauseStartedWallMs = 0L

        // Bluetooth SCO/HFP headset notice (non-blocking)
        if (currentMode == RecordMode.PLAN_B_SHIZUKU_REALTIME) {
            runCatching {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                @Suppress("DEPRECATION")
                val btActive = am.isBluetoothScoOn ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        am.communicationDevice?.type in setOf(
                            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
                        ))
                if (btActive) {
                    showToast(
                        tr(
                            "提示：检测到蓝牙耳机通话，若对方声音偏小可切换外放或在设置中调整音频源",
                            "Tip: Bluetooth headset detected. If the other side sounds quiet, try speakerphone or change Audio Source in Settings.",
                            "提示：偵測到藍牙耳機通話，若對方聲音偏小可切換擴音或在設定中調整音訊來源"
                        )
                    )
                }
            }
        }

        // On Android 14/15, create ONE persistent VirtualDisplay for monitor mode so Call #2+ never reuses MediaProjection token!
        val sharedVd = if (isMonitoringActive) {
            persistentVirtualDisplay ?: projection.createVirtualDisplay(
                "CallScreenRecorderMonitorDisplay",
                recW and -2,
                recH and -2,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                null,
                null,
                null
            ).also { persistentVirtualDisplay = it }
        } else null

        return try {
            val avRecorder = ScreenAudioVideoRecorder(
                mediaProjection = projection,
                outputFile = targetFile,
                width = recW,
                height = recH,
                dpi = dpi,
                videoBitrate = effectiveBitrate,
                fps = fps,
                useHevc = useHevc,
                keyFrameIntervalSec = effectiveKeyFrameSec,
                audioPipeReadFd = pipeReadFd,
                audioSampleRate = sampleRate,
                replaySegmentDir = replayDir,
                replayWindowMinutes = replayMinutes,
                existingVirtualDisplay = sharedVd
            )
            avRecorder.start()
            recorder = avRecorder
            isSessionRecording = true

            val modeLabel = when {
                isReplay -> tr(
                    "回溯缓存中（保留最近 ${replayMinutes} 分钟 · 点保存即锁定）",
                    "Replay buffering (last ${replayMinutes}m · tap Save to lock)",
                    "回溯快取中（保留最近 ${replayMinutes} 分鐘 · 點儲存即鎖定）"
                )
                autoTriggered -> tr("已自动开始录屏录音", "Auto recording started", "已自動開始錄影錄音")
                currentMode == RecordMode.PLAN_A_SYSTEM_MUX -> tr("方案 A：无声录屏中", "Plan A: Silent screen recording", "方案 A：無聲錄影中")
                else -> tr("方案 B：Shizuku 实时音画录制中", "Plan B: Shizuku live A/V recording", "方案 B：Shizuku 即時音畫錄製中")
            }

            RecorderStateHolder.update {
                it.copy(
                    isRecording = true,
                    isPaused = false,
                    activeMode = currentMode,
                    activeTriggerMode = activeTriggerMode,
                    isReplayBuffering = isReplay,
                    isReplayCommitted = false,
                    replayWindowMinutes = replayMinutes,
                    elapsedSec = 0L,
                    audioPeak = 0,
                    audioBytesWritten = 0L,
                    statusMessage = modeLabel
                )
            }
            updateNotification(modeLabel)

            if (showFloating) {
                showFloatingPill(isReplayUncommitted = isReplay)
            }
            if (autoTriggered) {
                showToast(
                    if (isReplay) {
                        tr("检测到通话，已开始静默回溯缓存", "Call detected. Silent replay buffering started.", "偵測到通話，已開始靜默回溯快取")
                    } else {
                        tr("检测到通话，已自动开始录屏录音", "Call detected. Auto recording started.", "偵測到通話，已自動開始錄影錄音")
                    }
                )
            }

            startTimerLoop()
            true
        } catch (t: Throwable) {
            RecorderStateHolder.update {
                it.copy(
                    isRecording = false,
                    statusMessage = tr("录屏启动失败：${t.message}", "Failed to start recording: ${t.message}", "錄影啟動失敗：${t.message}")
                )
            }
            endRecordingSession(saveOutput = false)
            false
        }
    }

    private fun handlePauseResume(pause: Boolean) {
        val rec = recorder ?: return
        if (!isSessionRecording) return
        if (pause && !rec.isPaused()) {
            pauseStartedWallMs = System.currentTimeMillis()
            rec.pause()
            RecorderStateHolder.update { it.copy(isPaused = true, statusMessage = tr("⏸ 已暂停", "⏸ Paused", "⏸ 已暫停")) }
            updateNotification(tr("⏸ 录屏已暂停", "⏸ Recording paused", "⏸ 錄影已暫停"))
            mainHandler.post {
                val state = RecorderStateHolder.state.value
                floatingOverlay?.setUiState(state.isReplayBuffering && !state.isReplayCommitted, isPaused = true)
            }
            if (usingPrivilegedOverlay) {
                scope.launch {
                    val state = RecorderStateHolder.state.value
                    try {
                        val sec = state.elapsedSec
                        val timeStr = String.format(tr("暂停 %02d:%02d", "Paused %02d:%02d", "暫停 %02d:%02d"), sec / 60, sec % 60)
                        ShizukuManager.getOrBindService(applicationContext)?.updateExcludedOverlay(
                            timeStr, 0, state.isReplayBuffering && !state.isReplayCommitted, true
                        )
                    } catch (_: Throwable) {
                    }
                }
            }
        } else if (!pause && rec.isPaused()) {
            if (pauseStartedWallMs > 0L) {
                pausedAccumulatedMs += (System.currentTimeMillis() - pauseStartedWallMs).coerceAtLeast(0L)
                pauseStartedWallMs = 0L
            }
            rec.resume()
            RecorderStateHolder.update { it.copy(isPaused = false, statusMessage = tr("▶ 已恢复录制", "▶ Recording resumed", "▶ 已恢復錄製")) }
            mainHandler.post {
                val state = RecorderStateHolder.state.value
                floatingOverlay?.setUiState(state.isReplayBuffering && !state.isReplayCommitted, isPaused = false)
            }
            if (usingPrivilegedOverlay) {
                scope.launch {
                    val state = RecorderStateHolder.state.value
                    try {
                        val sec = state.elapsedSec
                        val timeStr = String.format("%02d:%02d", sec / 60, sec % 60)
                        ShizukuManager.getOrBindService(applicationContext)?.updateExcludedOverlay(
                            timeStr, state.audioPeak, state.isReplayBuffering && !state.isReplayCommitted, false
                        )
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    private fun handleCommitReplay() {
        val rec = recorder ?: return
        if (!isSessionRecording) return
        rec.commitReplay()
        val mins = AppSettings.getReplayMinutes(this)
        RecorderStateHolder.update {
            it.copy(
                isReplayCommitted = true,
                statusMessage = tr("✅ 已锁定保存 · 含前 $mins 分钟", "✅ Locked to save · includes last ${mins}m", "✅ 已鎖定儲存 · 含前 $mins 分鐘")
            )
        }
        mainHandler.post {
            floatingOverlay?.setUiState(isReplayUncommitted = false, isPaused = rec.isPaused())
        }
        if (usingPrivilegedOverlay) {
            scope.launch {
                try {
                    val sec = RecorderStateHolder.state.value.elapsedSec
                    val timeStr = String.format("%02d:%02d", sec / 60, sec % 60)
                    ShizukuManager.getOrBindService(applicationContext)?.updateExcludedOverlay(
                        timeStr, RecorderStateHolder.state.value.audioPeak, false, rec.isPaused()
                    )
                } catch (_: Throwable) {
                }
            }
        }
        showToast(
            tr(
                "已锁定保存（含前 $mins 分钟），通话结束将自动合并",
                "Locked to save (includes last ${mins}m). Will auto-merge when call ends.",
                "已鎖定儲存（含前 $mins 分鐘），通話結束將自動合併"
            )
        )
    }

    private fun handleStopRecordingOnly() {
        scope.launch {
            endRecordingSession(saveOutput = true)
            if (!isMonitoringActive) {
                releaseProjection()
                stopSelf()
            } else {
                val scopeLabel = if (AppSettings.getAutoCallScope(applicationContext) == AutoCallScope.WECHAT_ONLY) {
                    tr("微信通话", "WeChat calls", "微信通話")
                } else {
                    tr("任意语音通话", "voice calls", "任意語音通話")
                }
                updateNotification(tr("监听中：等待${scopeLabel}", "Monitoring: waiting for $scopeLabel", "監聽中：等待${scopeLabel}"))
            }
        }
    }

    private fun handleStopAll() {
        scope.launch {
            stopAllInternal(saveOutput = isSessionRecording)
            stopSelf()
        }
    }

    private fun stopAllInternal(saveOutput: Boolean) {
        isMonitoringActive = false
        monitorJob?.cancel()
        monitorJob = null
        releaseMonitorWakeLock()

        endRecordingSession(saveOutput = saveOutput)
        releaseProjection()

        RecorderStateHolder.update {
            it.copy(
                isRecording = false,
                isMonitoring = false,
                isReplayBuffering = false,
                isReplayCommitted = false,
                audioPeak = 0
            )
        }
    }

    private fun startTimerLoop() {
        timerJob?.cancel()
        timerJob = scope.launch {
            var tickCount = 0
            while (isActive && isSessionRecording) {
                delay(500)
                tickCount++
                val isPausedNow = recorder?.isPaused() == true
                val activeMs = if (isPausedNow && pauseStartedWallMs > 0L) {
                    (pauseStartedWallMs - startWallTimeMs - pausedAccumulatedMs).coerceAtLeast(0L)
                } else {
                    (System.currentTimeMillis() - startWallTimeMs - pausedAccumulatedMs).coerceAtLeast(0L)
                }
                val sec = activeMs / 1000L
                val isReplay = RecorderStateHolder.state.value.isReplayBuffering
                val isCommitted = recorder?.isReplayCommitted() == true
                val uncommittedReplay = isReplay && !isCommitted

                var peak = 0
                var writtenBytes = 0L
                if (currentMode == RecordMode.PLAN_B_SHIZUKU_REALTIME && !isPausedNow) {
                    try {
                        val svc = ShizukuManager.getOrBindService(applicationContext)
                        if (svc != null) {
                            peak = svc.lastPeak
                            writtenBytes = svc.bytesWritten
                        }
                    } catch (_: Throwable) {
                    }
                }

                val timeStr = String.format("%02d:%02d", sec / 60, sec % 60)
                val kb = writtenBytes / 1024L
                val liveMsg = when {
                    isPausedNow -> tr("⏸ 已暂停 · $timeStr", "⏸ Paused · $timeStr", "⏸ 已暫停 · $timeStr")
                    uncommittedReplay -> tr("回溯缓存中 · $timeStr", "Replay buffering · $timeStr", "回溯快取中 · $timeStr")
                    isReplay && isCommitted -> tr("✅ 已锁定保存 · $timeStr", "✅ Locked to save · $timeStr", "✅ 已鎖定儲存 · $timeStr")
                    currentMode == RecordMode.PLAN_B_SHIZUKU_REALTIME -> tr("录制中 · $timeStr · 音频 ${kb}KB", "Recording · $timeStr · Audio ${kb}KB", "錄製中 · $timeStr · 音訊 ${kb}KB")
                    else -> tr("无声录屏中 · $timeStr", "Silent recording · $timeStr", "無聲錄影中 · $timeStr")
                }

                RecorderStateHolder.update {
                    it.copy(
                        elapsedSec = sec,
                        isPaused = isPausedNow,
                        audioPeak = peak,
                        audioBytesWritten = writtenBytes,
                        isReplayCommitted = isCommitted,
                        statusMessage = liveMsg
                    )
                }
                // Throttle notification updates to 1 Hz to avoid Android 12+ notification rate limiting
                if (tickCount % 2 == 0) {
                    updateNotification(liveMsg)
                }
                val pillLabel = when {
                    isPausedNow -> tr("暂停 $timeStr", "Paused $timeStr", "暫停 $timeStr")
                    uncommittedReplay -> tr("回溯 $timeStr", "Replay $timeStr", "回溯 $timeStr")
                    else -> timeStr
                }
                mainHandler.post {
                    floatingOverlay?.updateTimer(pillLabel, peak, uncommittedReplay, isPausedNow)
                }
                if (usingPrivilegedOverlay) {
                    try {
                        ShizukuManager.getOrBindService(applicationContext)?.updateExcludedOverlay(
                            pillLabel, peak, uncommittedReplay, isPausedNow
                        )
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    private fun endRecordingSession(saveOutput: Boolean) {
        if (!isSessionRecording && recorder == null) return
        isSessionRecording = false
        timerJob?.cancel()
        timerJob = null

        mainHandler.post {
            floatingOverlay?.hide()
            floatingOverlay = null
        }
        if (usingPrivilegedOverlay) {
            usingPrivilegedOverlay = false
            try {
                if (ShizukuManager.isPermissionGranted()) {
                    // Hide synchronously on current IO thread before potentially unbinding
                    kotlinx.coroutines.runBlocking {
                        ShizukuManager.getOrBindService(applicationContext)?.hideExcludedOverlay()
                    }
                }
            } catch (_: Throwable) {
            }
        }

        var shizukuFinalStatus = ""
        if (currentMode == RecordMode.PLAN_B_SHIZUKU_REALTIME) {
            try {
                shizukuFinalStatus = ShizukuManager.getOrBindServiceBlockingStatus(applicationContext)
                // Only stop capture (keep UserService bound if monitoring is still active!)
                if (isMonitoringActive) {
                    ShizukuManager.stopCaptureOnly()
                } else {
                    ShizukuManager.unbindService()
                }
            } catch (_: Throwable) {
            }
        }

        val stats = try {
            recorder?.stop()
        } catch (_: Throwable) {
            null
        }
        recorder = null

        val endWallTimeMs = System.currentTimeMillis()
        val file = currentOutputFile
        val replayDir = currentReplayDir
        currentOutputFile = null
        currentReplayDir = null

        if (!saveOutput || stats == null) {
            cleanupReplayDir(replayDir)
            RecorderStateHolder.update {
                it.copy(isRecording = false, isReplayBuffering = false, isReplayCommitted = false, audioPeak = 0)
            }
            return
        }

        // Case 1: Replay Buffer Mode
        if (stats.replayMode) {
            val validSegments = stats.segments.filter { it.exists() && it.length() > 1024 }
            if (validSegments.isEmpty()) {
                cleanupReplayDir(replayDir)
                RecorderStateHolder.update {
                    it.copy(
                        isRecording = false,
                        isReplayBuffering = false,
                        isReplayCommitted = false,
                        audioPeak = 0,
                        statusMessage = tr(
                            "通话时间过短，未生成可保存的回溯片段",
                            "Call too short — no replay segments recorded",
                            "通話時間過短，未產生可儲存的回溯片段"
                        )
                    )
                }
                return
            }

            if (!stats.replayCommitted) {
                val durSec = ((endWallTimeMs - startWallTimeMs) / 1000L).coerceAtLeast(1L)
                val sid = currentSessionId.ifBlank { PendingSessionStore.newSessionId() }
                val session = PendingRecordingSession(
                    sessionId = sid,
                    kind = PendingSessionKind.REPLAY_REVIEW,
                    replayDirPath = replayDir?.absolutePath ?: "",
                    segmentPaths = validSegments.map { it.absolutePath },
                    suggestedFileName = GallerySaver.generateFileName("CallRec_Replay"),
                    durationSec = durSec
                )
                val allPending = PendingSessionStore.upsertSession(applicationContext, session)
                val pending = PendingReplayReview(
                    sessionId = sid,
                    replayDirPath = session.replayDirPath,
                    segmentPaths = session.segmentPaths,
                    durationSec = durSec,
                    createdAtMs = session.createdAtMs
                )
                RecorderStateHolder.update {
                    it.copy(
                        isRecording = false,
                        isReplayBuffering = false,
                        isReplayCommitted = false,
                        audioPeak = 0,
                        pendingReplayReview = pending,
                        pendingSessions = allPending,
                        statusMessage = tr(
                            "通话已结束，待确认是否保存刚刚的回溯缓存（约 ${durSec} 秒，共 ${validSegments.size} 段）",
                            "Call ended. Confirm to save replay buffer (~${durSec}s, ${validSegments.size} segments).",
                            "通話已結束，待確認是否儲存剛剛的回溯快取（約 ${durSec} 秒，共 ${validSegments.size} 段）"
                        )
                    )
                }
                promptUserForPendingSession(session)
                return
            }

            // Already committed during call -> persist session first so concat/save failures stay recoverable!
            val sid = currentSessionId.ifBlank { PendingSessionStore.newSessionId() }
            val committedSession = PendingRecordingSession(
                sessionId = sid,
                kind = PendingSessionKind.REPLAY_SAVE_RETRY,
                replayDirPath = replayDir?.absolutePath ?: "",
                segmentPaths = validSegments.map { it.absolutePath },
                suggestedFileName = GallerySaver.generateFileName("CallRec_Replay"),
                durationSec = ((endWallTimeMs - startWallTimeMs) / 1000L).coerceAtLeast(1L)
            )
            PendingSessionStore.upsertSession(applicationContext, committedSession)
            finalizePendingSessionSave(committedSession)
            return
        }

        // Case 2: Normal Single-File Mode
        if (file == null || !file.exists() || file.length() == 0L) {
            RecorderStateHolder.update { it.copy(isRecording = false, audioPeak = 0) }
            return
        }

        if (currentMode == RecordMode.PLAN_B_SHIZUKU_REALTIME) {
            val prefix = if (activeTriggerMode == TriggerMode.AUTO_FULL) "CallRec_Auto" else "CallRec_Shizuku"
            val galleryName = GallerySaver.generateFileName(prefix)
            val uri = GallerySaver.saveVideoToGallery(applicationContext, file, galleryName)
            val saveDir = GallerySaver.getCurrentRelativeDir(applicationContext)
            val audioSummary = if (stats.hasAudioTrack) {
                tr(
                    "✅ 含音画双轨（视频 ${stats.videoFramesWritten} 帧 / 音频 ${stats.audioFramesWritten} 帧）",
                    "✅ Video & Audio (${stats.videoFramesWritten}v / ${stats.audioFramesWritten}a frames)",
                    "✅ 含音畫雙軌（影片 ${stats.videoFramesWritten} 幀／音訊 ${stats.audioFramesWritten} 幀）"
                )
            } else {
                tr(
                    "⚠️ 仅画面未录到音频轨（收到 ${stats.audioPcmBytesRead}B，$shizukuFinalStatus）",
                    "⚠️ Video only — no audio captured (${stats.audioPcmBytesRead}B, $shizukuFinalStatus)",
                    "⚠️ 僅畫面未錄到音訊軌（收到 ${stats.audioPcmBytesRead}B，$shizukuFinalStatus）"
                )
            }
            if (uri != null) {
                // ONLY delete source temp copy AFTER verified MediaStore write & publish!
                file.delete()
                file.parentFile?.let { parent ->
                    if (parent.name.startsWith("session_")) cleanupReplayDir(parent)
                }
                RecorderStateHolder.update {
                    it.copy(
                        isRecording = false,
                        isPaused = false,
                        audioPeak = 0,
                        lastOutputUri = uri.toString(),
                        lastOutputPath = "$saveDir/$galleryName",
                        statusMessage = tr(
                            "录制完成！$audioSummary\n已保存到：$saveDir/$galleryName",
                            "Recording complete! $audioSummary\nSaved to: $saveDir/$galleryName",
                            "錄製完成！$audioSummary\n已儲存到：$saveDir/$galleryName"
                        )
                    )
                }
                if (activeTriggerMode == TriggerMode.AUTO_FULL) {
                    showToast(
                        tr(
                            "通话结束，录屏已自动保存到录像库",
                            "Call ended. Recording saved to Library.",
                            "通話結束，錄影已自動儲存到錄影庫"
                        )
                    )
                }
            } else {
                // Save failed -> PRESERVE original file in persistent PendingSessionStore for safe retry!
                val sid = currentSessionId.ifBlank { PendingSessionStore.newSessionId() }
                val retrySession = PendingRecordingSession(
                    sessionId = sid,
                    kind = PendingSessionKind.SINGLE_SAVE_RETRY,
                    replayDirPath = file.parentFile?.absolutePath ?: "",
                    singleOrMergedFilePath = file.absolutePath,
                    suggestedFileName = galleryName,
                    durationSec = ((endWallTimeMs - startWallTimeMs) / 1000L).coerceAtLeast(1L),
                    lastError = tr(
                        "写入系统相册失败（可能存储空间不足），原片已安全保留，可清理空间后一键重试保存",
                        "Failed to save to gallery (storage may be low). Original preserved — free up space and retry.",
                        "寫入系統相簿失敗（可能儲存空間不足），原片已安全保留，可清理空間後一鍵重試儲存"
                    )
                )
                val allPending = PendingSessionStore.upsertSession(applicationContext, retrySession)
                RecorderStateHolder.update {
                    it.copy(
                        isRecording = false,
                        isPaused = false,
                        audioPeak = 0,
                        pendingSessions = allPending,
                        statusMessage = tr(
                            "⚠️ 写入相册失败，原片已安全保留在本地待恢复队列，请释放空间后点击「重试保存」",
                            "⚠️ Save to gallery failed. Original preserved in pending queue — free up space and tap Retry Save.",
                            "⚠️ 寫入相簿失敗，原片已安全保留在本機待復原佇列，請釋放空間後點擊「重試儲存」"
                        )
                    )
                }
                promptUserForPendingSession(retrySession)
                showToast(
                    tr(
                        "写入相册失败，已安全保留原片，可随时重试保存",
                        "Save failed. Original preserved for retry.",
                        "寫入相簿失敗，已安全保留原片，可隨時重試儲存"
                    )
                )
            }
        } else {
            val rawRecord = RawVideoRecord(
                filePath = file.absolutePath,
                fileName = file.name,
                startWallTimeMs = startWallTimeMs,
                endWallTimeMs = endWallTimeMs,
                durationMs = (endWallTimeMs - startWallTimeMs).coerceAtLeast(1000L)
            )
            RecorderStateHolder.update {
                it.copy(
                    isRecording = false,
                    audioPeak = 0,
                    pendingRawVideo = rawRecord,
                    statusMessage = tr(
                        "无声录屏已保存，正在自动检索匹配的系统通话录音...",
                        "Silent recording saved. Searching for matching system call audio...",
                        "無聲錄影已儲存，正在自動搜尋相符的系統通話錄音..."
                    )
                )
            }
            PlanACoordinator.autoMatchAndMux(applicationContext, rawRecord)
        }
    }

    private fun resolveTargetSession(sessionId: String?): PendingRecordingSession? {
        if (!sessionId.isNullOrBlank()) {
            PendingSessionStore.getSession(applicationContext, sessionId)?.let { return it }
        }
        return PendingSessionStore.getSessions(applicationContext).firstOrNull()
    }

    private fun handleSavePendingSession(sessionId: String?) {
        val session = resolveTargetSession(sessionId) ?: return
        dismissReplayPrompts(session.sessionId)
        scope.launch {
            finalizePendingSessionSave(session)
            if (!isMonitoringActive && !isSessionRecording) {
                stopSelf()
            }
        }
    }

    private fun handleDiscardPendingSession(sessionId: String?) {
        val session = resolveTargetSession(sessionId) ?: return
        dismissReplayPrompts(session.sessionId)
        scope.launch {
            val remaining = PendingSessionStore.removeSessionAndDeleteFiles(
                applicationContext,
                session.sessionId,
                markDiscarded = true
            )
            RecorderStateHolder.update {
                it.copy(
                    pendingReplayReview = remaining.firstOrNull { s -> s.kind == PendingSessionKind.REPLAY_REVIEW }?.let { s ->
                        PendingReplayReview(s.sessionId, s.replayDirPath, s.segmentPaths, s.durationSec, s.createdAtMs)
                    },
                    pendingSessions = remaining,
                    statusMessage = tr(
                        "已确认丢弃该待处理录像缓存，空间已释放",
                        "Pending recording cache discarded; space freed.",
                        "已確認捨棄該待處理錄影快取，空間已釋放"
                    )
                )
            }
            showToast(tr("已确认丢弃该缓存", "Cache discarded", "已確認捨棄該快取"))
            if (!isMonitoringActive && !isSessionRecording) {
                stopSelf()
            }
        }
    }

    private fun finalizePendingSessionSave(session: PendingRecordingSession) {
        val galleryName = session.suggestedFileName.ifBlank { GallerySaver.generateFileName("CallRec_Replay") }
        val saveDir = GallerySaver.getCurrentRelativeDir(applicationContext)

        // Step A: Obtain or build a verified merged/single MP4 (never delete segments until verified!)
        var readyFile: File? = session.singleOrMergedFilePath.takeIf { it.isNotBlank() }?.let { File(it) }
            ?.takeIf { it.isFile && it.length() > 16_384L }

        if (readyFile == null) {
            val segments = session.validSegmentFiles()
            if (segments.isEmpty()) {
                val remaining = PendingSessionStore.removeSessionAndDeleteFiles(applicationContext, session.sessionId)
                RecorderStateHolder.update {
                    it.copy(
                        isMuxing = false,
                        pendingSessions = remaining,
                        statusMessage = tr("未找到可保存的有效片段", "No valid segments found to save", "未找到可儲存的有效片段")
                    )
                }
                return
            }
            RecorderStateHolder.update {
                it.copy(
                    isRecording = false,
                    isMuxing = true,
                    statusMessage = tr(
                        "正在无损拼接回溯片段（共 ${segments.size} 段）...",
                        "Merging replay segments losslessly (${segments.size} segments)...",
                        "正在無損拼接回溯片段（共 ${segments.size} 段）..."
                    )
                )
            }
            val targetDir = session.replayDirPath.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }
                ?: PendingSessionStore.createSessionDir(applicationContext, session.sessionId)
            val mergedFile = File(targetDir, GallerySaver.generateFileName("ReplayMerged"))
            val concatRes = Mp4Concatenator.concat(segments, mergedFile, applicationContext)
            if (concatRes.isFailure || !mergedFile.isFile || mergedFile.length() <= 16_384L) {
                runCatching { mergedFile.delete() }
                val errMsg = concatRes.exceptionOrNull()?.message ?: tr("拼接结果为空", "Empty merge output", "拼接結果為空")
                // KEEP all original segments intact for retry!
                val failedSession = session.copy(
                    kind = PendingSessionKind.REPLAY_SAVE_RETRY,
                    lastError = tr(
                        "回溯拼接失败：$errMsg（原始片段已完整保留，可稍后重试）",
                        "Replay merge failed: $errMsg (original segments preserved for retry)",
                        "回溯拼接失敗：$errMsg（原始片段已完整保留，可稍後重試）"
                    )
                )
                val allPending = PendingSessionStore.upsertSession(applicationContext, failedSession)
                RecorderStateHolder.update {
                    it.copy(
                        isRecording = false,
                        isReplayBuffering = false,
                        isReplayCommitted = false,
                        isMuxing = false,
                        audioPeak = 0,
                        pendingSessions = allPending,
                        statusMessage = tr(
                            "⚠️ 回溯拼接失败：$errMsg（已保留原始片段，可重试保存）",
                            "⚠️ Replay merge failed: $errMsg (segments preserved for retry)",
                            "⚠️ 回溯拼接失敗：$errMsg（已保留原始片段，可重試儲存）"
                        )
                    )
                }
                return
            }
            // Persist mergedFile path FIRST before attempting gallery write
            val mergedSession = session.copy(
                kind = PendingSessionKind.REPLAY_SAVE_RETRY,
                singleOrMergedFilePath = mergedFile.absolutePath,
                lastError = ""
            )
            PendingSessionStore.upsertSession(applicationContext, mergedSession)
            readyFile = mergedFile
        }

        // Step B: Save verified MP4 to MediaStore; ONLY clean up files after verified publish!
        val uri = GallerySaver.saveVideoToGallery(applicationContext, readyFile, galleryName)
        if (uri != null) {
            val remaining = PendingSessionStore.removeSessionAndDeleteFiles(applicationContext, session.sessionId)
            RecorderStateHolder.update {
                it.copy(
                    isRecording = false,
                    isPaused = false,
                    isReplayBuffering = false,
                    isReplayCommitted = false,
                    isMuxing = false,
                    audioPeak = 0,
                    lastOutputUri = uri.toString(),
                    lastOutputPath = "$saveDir/$galleryName",
                    pendingReplayReview = remaining.firstOrNull { s -> s.kind == PendingSessionKind.REPLAY_REVIEW }?.let { s ->
                        PendingReplayReview(s.sessionId, s.replayDirPath, s.segmentPaths, s.durationSec, s.createdAtMs)
                    },
                    pendingSessions = remaining,
                    statusMessage = tr(
                        "✅ 录像已完整保存至：$saveDir/$galleryName",
                        "✅ Recording saved to: $saveDir/$galleryName",
                        "✅ 錄影已完整儲存至：$saveDir/$galleryName"
                    )
                )
            }
            showToast(tr("录像已保存到录像库与相册", "Saved to Library & Gallery", "錄影已儲存到錄影庫與相簿"))
        } else {
            // Gallery write failed -> KEEP mergedFile safely in pending_recordings for retry!
            val retrySession = session.copy(
                kind = if (session.segmentPaths.isNotEmpty()) PendingSessionKind.REPLAY_SAVE_RETRY else PendingSessionKind.SINGLE_SAVE_RETRY,
                singleOrMergedFilePath = readyFile.absolutePath,
                suggestedFileName = galleryName,
                lastError = tr(
                    "写入系统相册失败（可能空间不足），已保留完整成片，清理空间后可直接一键重试保存",
                    "Failed to save to gallery (storage may be low). Merged video preserved — free up space and retry.",
                    "寫入系統相簿失敗（可能空間不足），已保留完整成片，清理空間後可直接一鍵重試儲存"
                )
            )
            val allPending = PendingSessionStore.upsertSession(applicationContext, retrySession)
            RecorderStateHolder.update {
                it.copy(
                    isRecording = false,
                    isPaused = false,
                    isReplayBuffering = false,
                    isReplayCommitted = false,
                    isMuxing = false,
                    audioPeak = 0,
                    pendingSessions = allPending,
                    statusMessage = tr(
                        "⚠️ 写入相册失败，完整成片已安全保留，可稍后点击重试保存",
                        "⚠️ Save to gallery failed. Video preserved — tap Retry Save later.",
                        "⚠️ 寫入相簿失敗，完整成片已安全保留，可稍後點擊重試儲存"
                    )
                )
            }
            showToast(
                tr(
                    "写入相册失败，已安全保留成片，可稍后重试",
                    "Save failed. Video preserved for retry.",
                    "寫入相簿失敗，已安全保留成片，可稍後重試"
                )
            )
        }
    }

    private fun notificationIdForSession(sessionId: String): Int =
        REPLAY_PROMPT_NOTIFICATION_ID + (sessionId.hashCode() and 0x3FFF)

    private fun promptUserForPendingSession(session: PendingRecordingSession) {
        postPendingSessionNotification(session)
        if (session.kind != PendingSessionKind.REPLAY_REVIEW) return
        mainHandler.post {
            try {
                replayConfirmOverlay?.hide()
                val overlay = ReplayConfirmOverlay(
                    context = applicationContext,
                    onSaveClicked = {
                        startService(Intent(applicationContext, ScreenCaptureService::class.java).apply {
                            action = ACTION_SAVE_PENDING_REPLAY
                            putExtra(EXTRA_SESSION_ID, session.sessionId)
                        })
                    },
                    onDiscardClicked = {
                        startService(Intent(applicationContext, ScreenCaptureService::class.java).apply {
                            action = ACTION_DISCARD_PENDING_REPLAY
                            putExtra(EXTRA_SESSION_ID, session.sessionId)
                        })
                    }
                )
                overlay.show(session.durationSec, session.segmentPaths.size)
                replayConfirmOverlay = overlay
            } catch (_: Throwable) {
            }
        }
    }

    private fun dismissReplayPrompts(sessionId: String? = null) {
        mainHandler.post {
            replayConfirmOverlay?.hide()
            replayConfirmOverlay = null
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!sessionId.isNullOrBlank()) {
            nm.cancel(notificationIdForSession(sessionId))
        } else {
            nm.cancel(REPLAY_PROMPT_NOTIFICATION_ID)
        }
    }

    private fun postPendingSessionNotification(session: PendingRecordingSession) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            PROMPT_CHANNEL_ID,
            tr("录像保存确认提醒", "Recording Save Prompts", "錄影儲存確認提醒"),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = tr(
                "通话结束或保存失败时提醒确认保存或重试",
                "Prompts to save replay recordings or retry failed saves",
                "通話結束或儲存失敗時提醒確認儲存或重試"
            )
        }
        nm.createNotificationChannel(ch)

        val nid = notificationIdForSession(session.sessionId)
        val saveIntent = PendingIntent.getService(
            this,
            nid * 3 + 1,
            Intent(this, ScreenCaptureService::class.java).apply {
                action = ACTION_SAVE_PENDING_REPLAY
                putExtra(EXTRA_SESSION_ID, session.sessionId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val discardIntent = PendingIntent.getService(
            this,
            nid * 3 + 2,
            Intent(this, ScreenCaptureService::class.java).apply {
                action = ACTION_DISCARD_PENDING_REPLAY
                putExtra(EXTRA_SESSION_ID, session.sessionId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openIntent = PendingIntent.getActivity(
            this,
            nid * 3 + 3,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val timeStr = String.format("%02d:%02d", session.durationSec / 60, session.durationSec % 60)
        val title = when (session.kind) {
            PendingSessionKind.REPLAY_REVIEW -> tr("通话已结束，是否保存回溯录屏？", "Call ended — save replay recording?", "通話已結束，是否儲存回溯錄影？")
            PendingSessionKind.SINGLE_SAVE_RETRY, PendingSessionKind.REPLAY_SAVE_RETRY ->
                tr("录像写入相册失败（原片已安全保留）", "Save to gallery failed (original preserved)", "錄影寫入相簿失敗（原片已安全保留）")
            PendingSessionKind.CRASH_RECOVERED -> tr("发现可恢复的历史录像缓存", "Recoverable recording found", "發現可復原的歷史錄影快取")
        }
        val body = when (session.kind) {
            PendingSessionKind.REPLAY_REVIEW -> tr(
                "已缓存约 $timeStr（共 ${session.segmentPaths.size} 段），点击决定保存或丢弃",
                "Buffered ~$timeStr (${session.segmentPaths.size} segments). Tap to save or discard.",
                "已快取約 $timeStr（共 ${session.segmentPaths.size} 段），點擊決定儲存或捨棄"
            )
            else -> session.lastError.ifBlank {
                tr("点击立即重试保存至录像库", "Tap to retry saving to Library", "點擊立即重試儲存至錄影庫")
            }
        }
        val n = NotificationCompat.Builder(this, PROMPT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_save)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(false)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_save, tr("保存至录像库", "Save", "儲存至錄影庫"), saveIntent)
            .addAction(android.R.drawable.ic_menu_delete, tr("确认丢弃", "Discard", "確認捨棄"), discardIntent)
            .build()
        nm.notify(nid, n)
    }

    private fun cleanupReplayDir(dir: File?) {
        if (dir == null) return
        try {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        } catch (_: Throwable) {
        }
    }

    private fun releaseProjection() {
        val vd = persistentVirtualDisplay
        persistentVirtualDisplay = null
        if (vd != null) {
            try { vd.release() } catch (_: Throwable) {}
        }
        val proj = mediaProjection
        mediaProjection = null
        if (proj != null) {
            try {
                proj.unregisterCallback(projectionCallback)
            } catch (_: Throwable) {
            }
            try {
                proj.stop()
            } catch (_: Throwable) {
            }
        }
    }

    private fun showFloatingPill(isReplayUncommitted: Boolean) {
        val includeInVideo = AppSettings.getIncludeFloatingInVideo(applicationContext)
        if (!includeInVideo) {
            scope.launch {
                val shizukuReady = ShizukuManager.isPermissionGranted()
                var excludedShown = false
                if (shizukuReady) {
                    try {
                        val svc = ShizukuManager.getOrBindService(applicationContext)
                        if (svc != null) {
                            excludedShown = svc.showExcludedOverlay(isReplayUncommitted, overlayActionCallback)
                        }
                    } catch (_: Throwable) {
                        excludedShown = false
                    }
                }
                if (excludedShown) {
                    usingPrivilegedOverlay = true
                } else {
                    usingPrivilegedOverlay = false
                    // Always fall back to standard floating pill when overlay permission is granted,
                    // and NEVER falsely claim Shizuku is not running when Shizuku IS active!
                    if (android.provider.Settings.canDrawOverlays(applicationContext)) {
                        showNormalFloatingPill(isReplayUncommitted)
                        if (!shizukuReady) {
                            showToast(
                                tr(
                                    "未运行 Shizuku，已改用常规悬浮球显示",
                                    "Shizuku not running; using standard floating pill.",
                                    "未執行 Shizuku，已改用常規懸浮球顯示"
                                )
                            )
                        } else {
                            showToast(
                                tr(
                                    "当前系统限制隐私悬浮窗，已自动改用常规悬浮球",
                                    "Private overlay restricted by OS; using standard floating pill.",
                                    "目前系統限制隱私懸浮窗，已自動改用常規懸浮球"
                                )
                            )
                        }
                    } else if (!shizukuReady) {
                        showToast(
                            tr(
                                "请开启悬浮窗权限以显示录屏悬浮球（可在通知栏暂停/停止）",
                                "Grant overlay permission to show the floating pill (or use the notification controls).",
                                "請開啟懸浮窗權限以顯示錄影懸浮球（可在通知欄暫停／停止）"
                            )
                        )
                    }
                }
            }
            return
        }

        usingPrivilegedOverlay = false
        showNormalFloatingPill(isReplayUncommitted)
    }

    private fun showNormalFloatingPill(isReplayUncommitted: Boolean) {
        mainHandler.post {
            try {
                if (!android.provider.Settings.canDrawOverlays(applicationContext)) {
                    showToast(
                        tr(
                            "请先开启悬浮窗权限，才能在录屏时显示悬浮球",
                            "Grant overlay permission to show the floating pill while recording.",
                            "請先開啟懸浮窗權限，才能在錄影時顯示懸浮球"
                        )
                    )
                    return@post
                }
                floatingOverlay?.hide()
                val overlay = FloatingControlOverlay(
                    context = applicationContext,
                    onCommitReplayClicked = {
                        startService(Intent(applicationContext, ScreenCaptureService::class.java).apply {
                            action = ACTION_COMMIT_REPLAY
                        })
                    },
                    onPauseResumeClicked = {
                        startService(Intent(applicationContext, ScreenCaptureService::class.java).apply {
                            action = ACTION_TOGGLE_PAUSE
                        })
                    },
                    onStopClicked = {
                        startService(Intent(applicationContext, ScreenCaptureService::class.java).apply {
                            action = ACTION_STOP_RECORDING
                        })
                    }
                )
                overlay.show(isReplayUncommitted)
                floatingOverlay = overlay
            } catch (_: Throwable) {
            }
        }
    }

    private fun showToast(msg: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun computeRecordingMetrics(maxShortEdge: Int): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        val rawW = dm.widthPixels
        val rawH = dm.heightPixels
        val shortEdge = minOf(rawW, rawH)
        val scale = if (shortEdge > maxShortEdge) maxShortEdge.toFloat() / shortEdge else 1f
        val targetW = ((rawW * scale).toInt() / 2) * 2
        val targetH = ((rawH * scale).toInt() / 2) * 2
        return Triple(targetW.coerceAtLeast(480), targetH.coerceAtLeast(480), dm.densityDpi)
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            tr("通话录屏服务", "Call Screen Recording Service", "通話錄影服務"),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = tr(
                "通话录屏前台保活、自动监听与快捷控制",
                "Foreground service for call recording, auto-monitoring, and quick controls",
                "通話錄影前景保活、自動監聽與快捷控制"
            )
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(tr("通话录屏助手", "Call Screen Recorder", "通話錄影助手"))
            .setContentText(content)
            .setOngoing(true)
            .setContentIntent(openIntent)

        val state = RecorderStateHolder.state.value
        if (state.isRecording && state.isReplayBuffering && !state.isReplayCommitted) {
            val saveIntent = PendingIntent.getService(
                this,
                2,
                Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_COMMIT_REPLAY },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(android.R.drawable.ic_menu_save, tr("保存回溯", "Save Replay", "儲存回溯"), saveIntent)
        }
        if (state.isRecording) {
            if (!state.isReplayBuffering || state.isReplayCommitted) {
                val togglePauseIntent = PendingIntent.getService(
                    this,
                    4,
                    Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_TOGGLE_PAUSE },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(
                    if (state.isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause,
                    if (state.isPaused) tr("继续录屏", "Resume", "繼續錄影") else tr("暂停录屏", "Pause", "暫停錄影"),
                    togglePauseIntent
                )
            }
            val stopRecIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP_RECORDING },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(android.R.drawable.ic_media_pause, tr("停止录屏", "Stop", "停止錄影"), stopRecIntent)
        }
        if (isMonitoringActive) {
            val stopAllIntent = PendingIntent.getService(
                this,
                3,
                Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP_ALL },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, tr("退出监听", "Stop Monitor", "退出監聽"), stopAllIntent)
        }

        return builder.build()
    }

    private fun updateNotification(content: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(content))
    }
}
