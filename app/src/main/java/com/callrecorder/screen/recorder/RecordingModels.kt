package com.callrecorder.screen.recorder

import android.content.Context
import android.media.MediaRecorder
import com.callrecorder.screen.i18n.L10n
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RecordMode {
    PLAN_A_SYSTEM_MUX,
    PLAN_B_SHIZUKU_REALTIME
}

data class AudioSourceOption(
    val sourceId: Int,
    val title: String,
    val description: String,
    val recommendedSampleRate: Int,
    val titleEn: String = title,
    val descriptionEn: String = description,
    val titleTw: String = title,
    val descriptionTw: String = description
) {
    fun displayTitle(context: Context): String = L10n.t(context, title, titleEn, titleTw)
    fun displayDescription(context: Context): String = L10n.t(context, description, descriptionEn, descriptionTw)
}

object AudioSourceOptions {
    val ALL = listOf(
        AudioSourceOption(
            sourceId = MediaRecorder.AudioSource.MIC,
            title = "MIC 麦克风（推荐）",
            description = "实测荣耀微信通话可用且不抢麦；开免提可同时录下双方声音",
            recommendedSampleRate = 16000,
            titleEn = "MIC (Recommended)",
            descriptionEn = "Works with WeChat calls without mic conflict; speakerphone captures both sides",
            titleTw = "MIC 麥克風（推薦）",
            descriptionTw = "實測榮耀微信通話可用且不搶麥；開擴音可同時錄下雙方聲音"
        ),
        AudioSourceOption(
            sourceId = MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            title = "VOICE_COMMUNICATION 通话语音",
            description = "带系统人声降噪与回声抑制，适合嘈杂环境",
            recommendedSampleRate = 16000,
            titleEn = "VOICE_COMMUNICATION",
            descriptionEn = "System voice noise suppression & echo cancellation; good for noisy places",
            titleTw = "VOICE_COMMUNICATION 通話語音",
            descriptionTw = "帶系統人聲降噪與回聲抑制，適合嘈雜環境"
        ),
        AudioSourceOption(
            sourceId = MediaRecorder.AudioSource.VOICE_CALL,
            title = "VOICE_CALL 双向通话流",
            description = "部分机型支持直接内录上下行双向通话",
            recommendedSampleRate = 16000,
            titleEn = "VOICE_CALL (Uplink + Downlink)",
            descriptionEn = "Some devices support direct internal capture of both call sides",
            titleTw = "VOICE_CALL 雙向通話串流",
            descriptionTw = "部分機型支援直接內錄上下行雙向通話"
        ),
        AudioSourceOption(
            sourceId = MediaRecorder.AudioSource.VOICE_DOWNLINK,
            title = "VOICE_DOWNLINK 对方下行",
            description = "仅尝试捕获对方下行语音流（视机型支持）",
            recommendedSampleRate = 16000,
            titleEn = "VOICE_DOWNLINK (Remote)",
            descriptionEn = "Attempts to capture only the remote party's voice (device dependent)",
            titleTw = "VOICE_DOWNLINK 對方下行",
            descriptionTw = "僅嘗試擷取對方下行語音串流（視機型支援）"
        ),
        AudioSourceOption(
            sourceId = MediaRecorder.AudioSource.VOICE_RECOGNITION,
            title = "VOICE_RECOGNITION 语音识别",
            description = "较少系统音频处理，兼容性较好",
            recommendedSampleRate = 16000,
            titleEn = "VOICE_RECOGNITION",
            descriptionEn = "Minimal audio processing; broad device compatibility",
            titleTw = "VOICE_RECOGNITION 語音辨識",
            descriptionTw = "較少系統音訊處理，相容性較佳"
        ),
        AudioSourceOption(
            sourceId = MediaRecorder.AudioSource.UNPROCESSED,
            title = "UNPROCESSED 原始麦克风",
            description = "无系统增益与降噪的原始麦克风信号",
            recommendedSampleRate = 16000,
            titleEn = "UNPROCESSED (Raw Mic)",
            descriptionEn = "Raw microphone input without system gain or noise suppression",
            titleTw = "UNPROCESSED 原始麥克風",
            descriptionTw = "無系統增益與降噪的原始麥克風訊號"
        )
    )

    fun byId(id: Int): AudioSourceOption = ALL.firstOrNull { it.sourceId == id } ?: ALL.first()
}

data class RawVideoRecord(
    val filePath: String,
    val fileName: String,
    val startWallTimeMs: Long,
    val endWallTimeMs: Long,
    val durationMs: Long
)

data class PendingReplayReview(
    val sessionId: String = "",
    val replayDirPath: String,
    val segmentPaths: List<String>,
    val durationSec: Long,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class RecorderUiState(
    val isRecording: Boolean = false,
    val isPaused: Boolean = false,
    val isMonitoring: Boolean = false,
    val activeMode: RecordMode = RecordMode.PLAN_B_SHIZUKU_REALTIME,
    val activeTriggerMode: TriggerMode = TriggerMode.MANUAL,
    val isReplayBuffering: Boolean = false,
    val isReplayCommitted: Boolean = false,
    val replayWindowMinutes: Int = 10,
    val elapsedSec: Long = 0L,
    val audioPeak: Int = 0,
    val audioBytesWritten: Long = 0L,
    val statusMessage: String = "就绪",
    val lastOutputPath: String? = null,
    val lastOutputUri: String? = null,
    val pendingRawVideo: RawVideoRecord? = null,
    val pendingReplayReview: PendingReplayReview? = null,
    val pendingSessions: List<PendingRecordingSession> = emptyList(),
    val isMuxing: Boolean = false,
    val planANoMatchEventId: Long = 0L
)

object RecorderStateHolder {
    private val _state = MutableStateFlow(RecorderUiState())
    val state: StateFlow<RecorderUiState> = _state.asStateFlow()

    fun update(block: (RecorderUiState) -> RecorderUiState) {
        _state.value = block(_state.value)
    }
}
