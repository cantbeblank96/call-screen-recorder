package com.callrecorder.screen.mux

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.callrecorder.screen.MainActivity
import com.callrecorder.screen.R
import com.callrecorder.screen.i18n.tr
import com.callrecorder.screen.recorder.GallerySaver
import com.callrecorder.screen.recorder.NodeOpType
import com.callrecorder.screen.recorder.VideoTreeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

sealed class ProcessJobKind {
    data class Compress(val preset: TranscodePreset) : ProcessJobKind()
    data class Trim(val startMs: Long, val endMs: Long, val losslessFast: Boolean) : ProcessJobKind()
    data class Mosaic(val spec: MosaicSpec) : ProcessJobKind()
}

data class MediaProcessJob(
    val jobId: String = UUID.randomUUID().toString().take(8),
    val parentNodeId: String,
    val inputUri: Uri,
    val sourceDisplayName: String,
    val sourceSizeBytes: Long,
    val deleteOriginalOnSuccess: Boolean = false,
    val kind: ProcessJobKind
) {
    fun shortLabel(): String = when (kind) {
        is ProcessJobKind.Compress -> if (kind.preset.isAudioOnly) "提取纯语音 M4A" else "压缩 · ${kind.preset.title.substringBefore(" · ")}"
        is ProcessJobKind.Trim -> "剪辑 ${fmtMs(kind.startMs)}-${fmtMs(kind.endMs)}"
        is ProcessJobKind.Mosaic -> "区域打码 (${kind.spec.regions.size} 处)"
    }

    fun shortLabel(context: Context): String = when (kind) {
        is ProcessJobKind.Compress -> if (kind.preset.isAudioOnly) {
            context.tr("提取纯语音 M4A", "Extract M4A", "提取純語音 M4A")
        } else {
            context.tr("压缩 · ${kind.preset.shortTitle(context)}", "Compress · ${kind.preset.shortTitle(context)}", "壓縮 · ${kind.preset.shortTitle(context)}")
        }
        is ProcessJobKind.Trim -> context.tr("剪辑 ${fmtMs(kind.startMs)}-${fmtMs(kind.endMs)}", "Trim ${fmtMs(kind.startMs)}-${fmtMs(kind.endMs)}", "剪輯 ${fmtMs(kind.startMs)}-${fmtMs(kind.endMs)}")
        is ProcessJobKind.Mosaic -> context.tr("区域打码 (${kind.spec.regions.size} 处)", "Blur (${kind.spec.regions.size})", "區域打碼 (${kind.spec.regions.size} 處)")
    }

    private fun fmtMs(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return String.format("%02d:%02d", s / 60, s % 60)
    }
}

data class CompletedProcessEvent(
    val eventId: Long,
    val ok: Boolean,
    val title: String,
    val summary: String,
    val outputUri: Uri? = null,
    val mimeType: String = "video/mp4"
)

data class MediaProcessUiState(
    val isRunning: Boolean = false,
    val activeTitle: String = "",
    val activeFileName: String = "",
    val progress: Int = 0,
    val queuedCount: Int = 0,
    val lastCompleted: CompletedProcessEvent? = null
)

object MediaProcessStateHolder {
    private val _state = MutableStateFlow(MediaProcessUiState())
    val state: StateFlow<MediaProcessUiState> = _state.asStateFlow()

    internal fun update(transform: (MediaProcessUiState) -> MediaProcessUiState) {
        _state.update(transform)
    }
}

/**
 * Background Foreground Service executing queued video compression, audio extraction,
 * video trimming, and GPU region mosaic tasks without blocking the UI.
 * Automatically mounts every completed artifact as a child node in [VideoTreeStore].
 */
class MediaProcessService : Service() {

    companion object {
        private const val CHANNEL_PROGRESS = "media_process_progress"
        private const val CHANNEL_DONE = "media_process_done"
        private const val NOTI_PROGRESS_ID = 10099
        private const val ACTION_RUN_QUEUE = "com.callrecorder.screen.ACTION_RUN_MEDIA_QUEUE"
        private const val ACTION_CANCEL_ACTIVE = "com.callrecorder.screen.ACTION_CANCEL_MEDIA_JOB"

        private val jobQueue = ConcurrentLinkedQueue<MediaProcessJob>()
        private val activeCancelFlag = AtomicBoolean(false)
        private val doneNotiSeq = AtomicInteger(10100)
        private val workerLock = Any()

        fun isActiveNow(): Boolean = MediaProcessStateHolder.state.value.isRunning || jobQueue.isNotEmpty()

        fun enqueue(context: Context, job: MediaProcessJob) {
            jobQueue.add(job)
            MediaProcessStateHolder.update { cur ->
                if (cur.isRunning) cur.copy(queuedCount = jobQueue.size) else cur.copy(queuedCount = jobQueue.size)
            }
            val intent = Intent(context.applicationContext, MediaProcessService::class.java).apply {
                action = ACTION_RUN_QUEUE
            }
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun cancelCurrentAndQueue(context: Context) {
            activeCancelFlag.set(true)
            jobQueue.clear()
            MediaProcessStateHolder.update { it.copy(queuedCount = 0) }
            try {
                context.applicationContext.startService(
                    Intent(context.applicationContext, MediaProcessService::class.java).apply {
                        action = ACTION_CANCEL_ACTIVE
                    }
                )
            } catch (_: Throwable) {
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var workerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL_ACTIVE) {
            activeCancelFlag.set(true)
            jobQueue.clear()
            return START_NOT_STICKY
        }

        startForegroundCompat(buildProgressNotification(tr("准备后台处理媒体…", "Preparing media processing…", "準備背景處理媒體…"), "", 0, jobQueue.size))
        ensureWorkerRunning()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 (API 35) dataSync FGS timeout handler: gracefully cancel and stopSelf()
        activeCancelFlag.set(true)
        jobQueue.clear()
        MediaProcessStateHolder.update {
            it.copy(isRunning = false, activeTitle = "", activeFileName = "", progress = 0, queuedCount = 0)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        activeCancelFlag.set(true)
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTI_PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTI_PROGRESS_ID, notification)
        }
    }

    private fun ensureWorkerRunning() {
        synchronized(workerLock) {
            if (workerJob?.isActive == true) return
            workerJob = scope.launch {
                try {
                    while (true) {
                        val job = synchronized(workerLock) { jobQueue.poll() } ?: break
                        activeCancelFlag.set(false)
                        processOneJob(job)
                    }
                } finally {
                    val shouldStop = synchronized(workerLock) {
                        if (jobQueue.isEmpty()) {
                            workerJob = null
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldStop) {
                        MediaProcessStateHolder.update {
                            it.copy(isRunning = false, activeTitle = "", activeFileName = "", progress = 0, queuedCount = 0)
                        }
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        ensureWorkerRunning()
                    }
                }
            }
        }
    }

    private fun processOneJob(job: MediaProcessJob) {
        val label = job.shortLabel(this)
        var lastNotiUpdateMs = 0L

        fun reportProgress(pct: Int) {
            MediaProcessStateHolder.update {
                it.copy(
                    isRunning = true,
                    activeTitle = label,
                    activeFileName = job.sourceDisplayName,
                    progress = pct,
                    queuedCount = jobQueue.size
                )
            }
            val now = System.currentTimeMillis()
            if (pct == 0 || pct == 100 || now - lastNotiUpdateMs >= 500L) {
                lastNotiUpdateMs = now
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(
                    NOTI_PROGRESS_ID,
                    buildProgressNotification(label, job.sourceDisplayName, pct, jobQueue.size)
                )
            }
        }

        reportProgress(0)

        val baseName = job.sourceDisplayName.substringBeforeLast('.')
        val isAudio = (job.kind is ProcessJobKind.Compress && job.kind.preset.isAudioOnly)
        val ext = if (isAudio) "m4a" else "mp4"
        val suffix = when (val k = job.kind) {
            is ProcessJobKind.Compress -> k.preset.suffix
            is ProcessJobKind.Trim -> "_Trim"
            is ProcessJobKind.Mosaic -> "_Mosaic"
        }
        val tsTag = (System.currentTimeMillis() / 1000L) % 10000
        val outDisplayName = "${baseName}${suffix}_$tsTag.$ext"
        val tmpFile = File(cacheDir, "bg_proc_${job.jobId}.$ext")

        val result = when (val k = job.kind) {
            is ProcessJobKind.Compress -> VideoTranscoder.transcode(
                context = applicationContext,
                inputUri = job.inputUri,
                outputFile = tmpFile,
                preset = k.preset,
                isCancelled = { activeCancelFlag.get() },
                onProgress = { reportProgress(it) }
            )
            is ProcessJobKind.Trim -> VideoTranscoder.trimVideo(
                context = applicationContext,
                inputUri = job.inputUri,
                outputFile = tmpFile,
                startMs = k.startMs,
                endMs = k.endMs,
                losslessFast = k.losslessFast,
                isCancelled = { activeCancelFlag.get() },
                onProgress = { reportProgress(it) }
            )
            is ProcessJobKind.Mosaic -> VideoTranscoder.applyMosaic(
                context = applicationContext,
                inputUri = job.inputUri,
                outputFile = tmpFile,
                mosaicSpec = k.spec,
                isCancelled = { activeCancelFlag.get() },
                onProgress = { reportProgress(it) }
            )
        }

        if (activeCancelFlag.get()) {
            tmpFile.delete()
            MediaProcessStateHolder.update {
                it.copy(
                    lastCompleted = CompletedProcessEvent(
                        eventId = System.currentTimeMillis(),
                        ok = false,
                        title = tr("已取消后台任务", "Task cancelled", "已取消背景任務"),
                        summary = tr("$label（${job.sourceDisplayName}）已取消。", "$label (${job.sourceDisplayName}) cancelled.", "$label（${job.sourceDisplayName}）已取消。")
                    )
                )
            }
            return
        }

        var savedUri: Uri? = null
        if (result.ok && result.outputFile != null) {
            savedUri = if (isAudio) {
                GallerySaver.saveAudioToMusic(applicationContext, result.outputFile, outDisplayName)
            } else {
                GallerySaver.saveVideoToGallery(applicationContext, result.outputFile, outDisplayName)
            }
        }
        tmpFile.delete()

        if (!result.ok || savedUri == null) {
            val errMsg = result.error.ifEmpty { tr("保存到媒体库失败，请检查剩余空间", "Failed to save to library; check free space", "儲存到媒體庫失敗，請檢查剩餘空間") }
            val evt = CompletedProcessEvent(
                eventId = System.currentTimeMillis(),
                ok = false,
                title = tr("后台处理失败", "Processing failed", "背景處理失敗"),
                summary = tr("$label 失败：$errMsg", "$label failed: $errMsg", "$label 失敗：$errMsg")
            )
            MediaProcessStateHolder.update { it.copy(lastCompleted = evt) }
            postDoneNotification(evt.title, evt.summary)
            return
        }

        // Register newly generated media as a child node under parentNodeId in VideoTreeStore!
        val newMediaId = runCatching { ContentUris.parseId(savedUri) }.getOrDefault(-1L)
        val opType = when (val k = job.kind) {
            is ProcessJobKind.Compress -> if (k.preset.isAudioOnly) NodeOpType.AUDIO else NodeOpType.COMPRESS
            is ProcessJobKind.Trim -> NodeOpType.TRIM
            is ProcessJobKind.Mosaic -> NodeOpType.MOSAIC
        }
        val opDetail = when (val k = job.kind) {
            is ProcessJobKind.Compress -> result.actualCodecLabel.ifEmpty { k.preset.localizedTitle(this) }
            is ProcessJobKind.Trim -> "${fmtMs(k.startMs)}-${fmtMs(k.endMs)} · " + if (k.losslessFast) tr("无损", "Lossless", "無損") else tr("精确", "Accurate", "精確")
            is ProcessJobKind.Mosaic -> if (k.spec.solidBlockMode) {
                tr("${k.spec.regions.size} 处遮挡", "${k.spec.regions.size} mask(s)", "${k.spec.regions.size} 處遮擋")
            } else {
                tr("${k.spec.regions.size} 处马赛克", "${k.spec.regions.size} blur(s)", "${k.spec.regions.size} 處馬賽克")
            }
        }
        val relPath = if (isAudio) "Music/CallScreenRecorder/" else "${GallerySaver.getCurrentRelativeDir(applicationContext)}/"
        if (newMediaId >= 0L) {
            VideoTreeStore.registerDerivedNode(
                context = applicationContext,
                parentNodeId = job.parentNodeId,
                mediaStoreId = newMediaId,
                mediaUri = savedUri,
                isAudio = isAudio,
                displayName = outDisplayName,
                opType = opType,
                opDetail = opDetail,
                sizeBytes = result.outputSizeBytes,
                durationMs = result.durationMs,
                relativePath = relPath,
                resolution = result.resolution
            )
        }

        var origConvertedToEmpty = false
        if (job.deleteOriginalOnSuccess) {
            val outcome = VideoTreeStore.deleteNodeMedia(applicationContext, job.parentNodeId)
            origConvertedToEmpty = (outcome == com.callrecorder.screen.recorder.DeleteNodeOutcome.CONVERTED_TO_EMPTY_NODE)
        }

        val origMb = job.sourceSizeBytes / (1024.0 * 1024.0)
        val newMb = result.outputSizeBytes / (1024.0 * 1024.0)
        val savedPct = if (job.sourceSizeBytes > 0L) {
            ((1.0 - result.outputSizeBytes.toDouble() / job.sourceSizeBytes.toDouble()) * 100.0)
        } else 0.0

        val summary = buildString {
            append("$outDisplayName\n")
            append(tr("规格：${result.actualCodecLabel}\n", "Format: ${result.actualCodecLabel}\n", "規格：${result.actualCodecLabel}\n"))
            append(tr("体积：%.2f MB → %.2f MB", "Size: %.2f MB → %.2f MB", "體積：%.2f MB → %.2f MB").format(origMb, newMb))
            if (savedPct > 0.5) append(tr("（节省 %.1f%%）", " (saved %.1f%%)", "（節省 %.1f%%）").format(savedPct))
            if (origConvertedToEmpty) {
                append(tr("\n已删除原文件，原节点已自动保留为录像组空节点。", "\nOriginal deleted; kept as an empty tree node.", "\n已刪除原檔案，原節點已自動保留為錄影組空節點。"))
            }
        }
        val doneTitle = when (opType) {
            NodeOpType.AUDIO -> tr("纯语音音频提取完成", "Audio extracted", "純語音音訊提取完成")
            NodeOpType.COMPRESS -> tr("后台视频压缩完成", "Video compressed", "背景影片壓縮完成")
            NodeOpType.TRIM -> tr("视频剪辑完成", "Video trimmed", "影片剪輯完成")
            NodeOpType.MOSAIC -> tr("视频区域打码完成", "Blur applied", "影片區域打碼完成")
            else -> tr("处理完成", "Processing complete", "處理完成")
        }
        val evt = CompletedProcessEvent(
            eventId = System.currentTimeMillis(),
            ok = true,
            title = doneTitle,
            summary = summary,
            outputUri = savedUri,
            mimeType = if (isAudio) "audio/mp4" else "video/mp4"
        )
        MediaProcessStateHolder.update { it.copy(lastCompleted = evt) }
        postDoneNotification(doneTitle, "$outDisplayName · %.1f MB → %.1f MB".format(origMb, newMb))
    }

    private fun fmtMs(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return String.format("%02d:%02d", s / 60, s % 60)
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_PROGRESS, tr("后台视频处理进度", "Background Processing", "背景影片處理進度"), NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_DONE, tr("视频处理完成提醒", "Processing Complete", "影片處理完成提醒"), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }

    private fun buildProgressNotification(title: String, fileName: String, pct: Int, queued: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, MediaProcessService::class.java).apply { action = ACTION_CANCEL_ACTIVE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val extraQueue = if (queued > 0) tr(" · 排队 +$queued", " · +$queued queued", " · 排隊 +$queued") else ""
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("$title ($pct%$extraQueue)")
            .setContentText(fileName)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, pct, pct == 0)
            .setContentIntent(openIntent)
            .addAction(0, tr("取消", "Cancel", "取消"), cancelIntent)
            .build()
    }

    private fun postDoneNotification(title: String, text: String) {
        try {
            val openIntent = PendingIntent.getActivity(
                this, 2,
                Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(this, CHANNEL_DONE)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openIntent)
                .build()
            getSystemService(NotificationManager::class.java).notify(doneNotiSeq.incrementAndGet(), n)
        } catch (_: Throwable) {
        }
    }
}
