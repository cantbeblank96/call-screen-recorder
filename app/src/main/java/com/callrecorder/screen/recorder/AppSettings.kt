package com.callrecorder.screen.recorder

import android.content.Context
import android.media.MediaRecorder
import android.os.Environment
import android.os.StatFs
import com.callrecorder.screen.i18n.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class TriggerMode {
    MANUAL,           // 手动开始/停止
    AUTO_FULL,        // 自动全量录制（来电/通话自动开始，挂断自动保存）
    REPLAY_BUFFER     // 回溯录制（通话自动静默缓存最近 N 分钟，点保存才保留前 N 分钟并继续录完）
}

enum class AutoCallScope {
    WECHAT_ONLY,      // 仅微信通话
    ANY_VOIP          // 任意语音通话（微信/QQ/钉钉/飞书等）
}

enum class VideoQuality(val label: String, val maxShortEdge: Int, val bitrate: Int) {
    HD_720P("720P 高清（推荐 · 省空间）", 720, 4_500_000),
    FHD_1080P("1080P 超清（画质细腻）", 1080, 8_000_000);

    fun displayLabel(context: Context): String = when (this) {
        HD_720P -> context.tr("720P 高清（推荐 · 省空间）", "720P HD (Recommended · Compact)", "720P 高畫質（推薦 · 省空間）")
        FHD_1080P -> context.tr("1080P 超清（画质细腻）", "1080P Full HD (Sharp)", "1080P 超高畫質（畫質細膩）")
    }
}

object AppSettings {
    private const val PREF = "call_recorder_prefs"

    private fun sp(context: Context) = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun getRecordMode(context: Context): RecordMode {
        val raw = sp(context).getString("mode", RecordMode.PLAN_B_SHIZUKU_REALTIME.name)
        return runCatching { RecordMode.valueOf(raw!!) }.getOrDefault(RecordMode.PLAN_B_SHIZUKU_REALTIME)
    }

    fun setRecordMode(context: Context, mode: RecordMode) {
        sp(context).edit().putString("mode", mode.name).apply()
    }

    fun getTriggerMode(context: Context): TriggerMode {
        val raw = sp(context).getString("trigger_mode", TriggerMode.MANUAL.name)
        return runCatching { TriggerMode.valueOf(raw!!) }.getOrDefault(TriggerMode.MANUAL)
    }

    fun setTriggerMode(context: Context, mode: TriggerMode) {
        sp(context).edit().putString("trigger_mode", mode.name).apply()
    }

    fun getAutoCallScope(context: Context): AutoCallScope {
        val raw = sp(context).getString("auto_call_scope", AutoCallScope.WECHAT_ONLY.name)
        return runCatching { AutoCallScope.valueOf(raw!!) }.getOrDefault(AutoCallScope.WECHAT_ONLY)
    }

    fun setAutoCallScope(context: Context, scope: AutoCallScope) {
        sp(context).edit().putString("auto_call_scope", scope.name).apply()
    }

    fun getReplayMinutes(context: Context): Int {
        return sp(context).getInt("replay_minutes", 10).coerceIn(1, 30)
    }

    fun setReplayMinutes(context: Context, minutes: Int) {
        sp(context).edit().putInt("replay_minutes", minutes.coerceIn(1, 30)).apply()
    }

    fun getAudioSource(context: Context): Int {
        return sp(context).getInt("audio_source", MediaRecorder.AudioSource.MIC)
    }

    fun setAudioSource(context: Context, source: Int) {
        sp(context).edit().putInt("audio_source", source).apply()
    }

    fun getAudioGain(context: Context): Float {
        return sp(context).getFloat("audio_gain", 1.5f).coerceIn(1.0f, 4.0f)
    }

    fun setAudioGain(context: Context, gain: Float) {
        sp(context).edit().putFloat("audio_gain", gain.coerceIn(1.0f, 4.0f)).apply()
    }

    fun getShowFloating(context: Context): Boolean {
        return sp(context).getBoolean("show_floating", true)
    }

    fun setShowFloating(context: Context, show: Boolean) {
        sp(context).edit().putBoolean("show_floating", show).apply()
    }

    /**
     * Whether the floating control pill should be recorded into the output video.
     * Default false = visible & interactive on the physical display, yet excluded from video (via Shizuku).
     */
    fun getIncludeFloatingInVideo(context: Context): Boolean {
        return sp(context).getBoolean("include_floating_in_video", false)
    }

    fun setIncludeFloatingInVideo(context: Context, include: Boolean) {
        sp(context).edit().putBoolean("include_floating_in_video", include).apply()
    }

    fun getVideoQuality(context: Context): VideoQuality {
        val raw = sp(context).getString("video_quality", VideoQuality.HD_720P.name)
        return runCatching { VideoQuality.valueOf(raw!!) }.getOrDefault(VideoQuality.HD_720P)
    }

    fun setVideoQuality(context: Context, quality: VideoQuality) {
        sp(context).edit().putString("video_quality", quality.name).apply()
    }

    fun getVideoFps(context: Context): Int {
        return sp(context).getInt("video_fps", 30).let { if (it == 24 || it == 30) it else 30 }
    }

    fun setVideoFps(context: Context, fps: Int) {
        sp(context).edit().putInt("video_fps", fps).apply()
    }

    fun getSaveRelativeDir(context: Context): String {
        val raw = sp(context).getString("save_relative_dir", "Movies/CallScreenRecorder")
            ?.trim()?.trim('/')
        if (raw.isNullOrEmpty()) return "Movies/CallScreenRecorder"
        return if (raw.startsWith("Movies/") || raw.startsWith("DCIM/") || raw == "Movies" || raw == "DCIM") {
            raw
        } else {
            "Movies/$raw"
        }
    }

    fun setSaveRelativeDir(context: Context, rawPath: String) {
        val cleaned = rawPath.trim().replace('\\', '/').trim('/')
        val normalized = when {
            cleaned.isEmpty() -> "Movies/CallScreenRecorder"
            cleaned.startsWith("Movies/") || cleaned.startsWith("DCIM/") || cleaned == "Movies" || cleaned == "DCIM" -> cleaned
            else -> "Movies/$cleaned"
        }
        val known = getKnownSaveDirs(context).toMutableSet()
        known.add(normalized)
        known.add("Movies/CallScreenRecorder")
        sp(context).edit()
            .putString("save_relative_dir", normalized)
            .putStringSet("known_save_dirs", known)
            .apply()
    }

    fun getKnownSaveDirs(context: Context): Set<String> {
        val saved = sp(context).getStringSet("known_save_dirs", null) ?: emptySet()
        return saved + setOf("Movies/CallScreenRecorder", getSaveRelativeDir(context))
    }

    /**
     * Space-Saving Call Mode (OFF by default per user preference):
     * Uses 720P + 15 FPS + dynamic VBR low bitrate (~1.8 Mbps H.264 / ~1.5 Mbps H.265)
     * cutting recording size to ~1/3 (~150-200 MB per 15 min).
     */
    fun isSpaceSavingCallMode(context: Context): Boolean {
        return sp(context).getBoolean("space_saving_call_mode", false)
    }

    fun setSpaceSavingCallMode(context: Context, enabled: Boolean) {
        sp(context).edit().putBoolean("space_saving_call_mode", enabled).apply()
    }

    /** Optional hardware H.265 (HEVC) video encoding (OFF by default for widest player compatibility). */
    fun getUseHevcEncoder(context: Context): Boolean {
        return sp(context).getBoolean("use_hevc_encoder", false)
    }

    fun setUseHevcEncoder(context: Context, enabled: Boolean) {
        sp(context).edit().putBoolean("use_hevc_encoder", enabled).apply()
    }

    const val LOW_STORAGE_THRESHOLD_BYTES: Long = 10L * 1024L * 1024L * 1024L // 10 GiB

    fun getAvailableStorageBytes(): Long {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            stat.availableBytes
        } catch (_: Throwable) {
            Long.MAX_VALUE
        }
    }

    fun shouldShowLowStoragePromptToday(context: Context): Boolean {
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        return sp(context).getString("low_storage_dismissed_day", "") != today
    }

    fun markLowStoragePromptDismissedToday(context: Context) {
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        sp(context).edit().putString("low_storage_dismissed_day", today).apply()
    }

    fun hasShownFirstInstallDemoPrompt(context: Context): Boolean {
        return sp(context).getBoolean("shown_first_install_demo_prompt", false)
    }

    fun markFirstInstallDemoPromptShown(context: Context) {
        sp(context).edit().putBoolean("shown_first_install_demo_prompt", true).apply()
    }
}
