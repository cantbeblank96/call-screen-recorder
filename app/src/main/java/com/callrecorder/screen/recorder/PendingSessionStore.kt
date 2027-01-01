package com.callrecorder.screen.recorder

import android.content.Context
import com.callrecorder.screen.i18n.tr
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class PendingSessionKind {
    REPLAY_REVIEW,
    REPLAY_SAVE_RETRY,
    SINGLE_SAVE_RETRY,
    CRASH_RECOVERED
}

data class PendingRecordingSession(
    val sessionId: String,
    val kind: PendingSessionKind,
    val replayDirPath: String = "",
    val segmentPaths: List<String> = emptyList(),
    val singleOrMergedFilePath: String = "",
    val suggestedFileName: String = "",
    val durationSec: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastError: String = ""
) {
    fun hasRecoverableMedia(): Boolean {
        if (singleOrMergedFilePath.isNotBlank()) {
            val f = File(singleOrMergedFilePath)
            if (f.isFile && f.length() > 16_384L) return true
        }
        return segmentPaths.any {
            val f = File(it)
            f.isFile && f.length() > 16_384L
        }
    }

    fun validSegmentFiles(): List<File> =
        segmentPaths.map { File(it) }.filter { it.isFile && it.length() > 16_384L }
}

/**
 * Persistent multi-session queue for unconfirmed replay buffers, failed gallery saves,
 * and crash-recovered recordings. Stored under `filesDir/pending_recordings/` so the OS
 * cache cleaner never evicts the user's last recoverable copy.
 */
object PendingSessionStore {

    private const val PREF_NAME = "csr_pending_sessions_v1"
    private const val KEY_SESSIONS_JSON = "sessions_json"
    private const val KEY_DISCARDED_DIRS = "discarded_dirs_json"
    private const val MIN_VALID_MP4_BYTES = 16_384L

    private val lock = Any()

    private fun sp(context: Context) = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun sessionsRootDir(context: Context): File =
        File(context.filesDir, "pending_recordings").apply { mkdirs() }

    fun newSessionId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

    fun createSessionDir(context: Context, sessionId: String): File =
        File(sessionsRootDir(context), "session_$sessionId").apply { mkdirs() }

    fun getSessions(context: Context): List<PendingRecordingSession> = synchronized(lock) {
        loadSessionsLocked(context).filter { it.hasRecoverableMedia() }
    }

    fun getSession(context: Context, sessionId: String): PendingRecordingSession? = synchronized(lock) {
        loadSessionsLocked(context).firstOrNull { it.sessionId == sessionId }
    }

    fun upsertSession(context: Context, session: PendingRecordingSession): List<PendingRecordingSession> =
        synchronized(lock) {
            val existing = loadSessionsLocked(context).filterNot { it.sessionId == session.sessionId }
            val updated = (listOf(session) + existing).sortedByDescending { it.createdAtMs }
            saveSessionsLocked(context, updated)
            updated
        }

    /**
     * Permanently removes a session from the queue and deletes its underlying files.
     * MUST only be called AFTER a verified MediaStore save OR explicit user discard!
     */
    fun removeSessionAndDeleteFiles(
        context: Context,
        sessionId: String,
        markDiscarded: Boolean = false
    ): List<PendingRecordingSession> = synchronized(lock) {
        val all = loadSessionsLocked(context)
        val target = all.firstOrNull { it.sessionId == sessionId }
        val remaining = all.filterNot { it.sessionId == sessionId }
        saveSessionsLocked(context, remaining)

        if (target != null) {
            if (markDiscarded && target.replayDirPath.isNotBlank()) {
                recordDiscardedDirLocked(context, target.replayDirPath)
            }
            if (target.singleOrMergedFilePath.isNotBlank()) {
                runCatching { File(target.singleOrMergedFilePath).delete() }
            }
            target.segmentPaths.forEach { p ->
                runCatching { File(p).delete() }
            }
            if (target.replayDirPath.isNotBlank()) {
                runCatching { File(target.replayDirPath).deleteRecursively() }
            }
        }
        remaining
    }

    /**
     * Runs safely on app startup when no recording/muxing is active:
     * 1. Discovers any untracked playable recordings left behind by an abrupt process kill
     *    and registers them as CRASH_RECOVERED sessions (respecting previously discarded dirs).
     * 2. Cleans ONLY broken/zero-byte debris and stale background transcode temp files (>2h old).
     */
    fun discoverCrashSessionsAndSweepDebris(
        context: Context,
        activeSessionDirPath: String? = null,
        isMediaProcessing: Boolean = false
    ): List<PendingRecordingSession> = synchronized(lock) {
        val current = loadSessionsLocked(context).toMutableList()
        val trackedDirs = current.mapNotNull { it.replayDirPath.takeIf(String::isNotBlank) }.toMutableSet()
        val trackedFiles = current.mapNotNull { it.singleOrMergedFilePath.takeIf(String::isNotBlank) }.toMutableSet()
        val discardedDirs = loadDiscardedDirsLocked(context)
        var dirty = false

        // Drop stale entries whose files no longer exist on disk
        val validCurrent = current.filter { it.hasRecoverableMedia() }.toMutableList()
        if (validCurrent.size != current.size) {
            dirty = true
        }

        // Scan persistent pending_recordings/ and legacy cacheDir/replay_buf/ for orphaned playable media
        val scanRoots = listOf(
            sessionsRootDir(context),
            File(context.cacheDir, "replay_buf")
        )
        for (root in scanRoots) {
            if (!root.exists() || !root.isDirectory) continue
            root.listFiles()?.forEach { entry ->
                val abs = entry.absolutePath
                if (activeSessionDirPath != null && abs == activeSessionDirPath) return@forEach
                if (abs in discardedDirs) {
                    runCatching { entry.deleteRecursively() }
                    return@forEach
                }
                if (entry.isDirectory && entry.name.startsWith("session_")) {
                    if (abs in trackedDirs) return@forEach
                    val mp4s = entry.listFiles()
                        ?.filter { it.isFile && it.extension.equals("mp4", ignoreCase = true) && it.length() > MIN_VALID_MP4_BYTES }
                        ?.sortedBy { it.name }
                        .orEmpty()
                    if (mp4s.isEmpty()) {
                        // Safe to sweep genuinely empty/corrupt leftover directory
                        runCatching { entry.deleteRecursively() }
                    } else {
                        val sid = entry.name.removePrefix("session_").ifBlank { newSessionId() }
                        val merged = mp4s.firstOrNull { it.name.startsWith("ReplayMerged_") || it.name.startsWith("ShizukuRec_") }
                        val segs = mp4s.filter { it.name.startsWith("seg_") }
                        val recovered = PendingRecordingSession(
                            sessionId = sid,
                            kind = PendingSessionKind.CRASH_RECOVERED,
                            replayDirPath = abs,
                            segmentPaths = segs.map { it.absolutePath },
                            singleOrMergedFilePath = merged?.absolutePath ?: "",
                            suggestedFileName = GallerySaver.generateFileName("CallRec_Recovered"),
                            durationSec = (segs.size * 30L).coerceAtLeast(10L),
                            createdAtMs = entry.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastError = context.tr(
                                "检测到上次录屏异常中断留下的可恢复片段",
                                "Found recoverable segments from an interrupted recording",
                                "偵測到上次錄影異常中斷留下的可復原片段"
                            )
                        )
                        validCurrent.add(recovered)
                        trackedDirs.add(abs)
                        dirty = true
                    }
                } else if (entry.isFile && entry.extension.equals("mp4", ignoreCase = true)) {
                    if (abs in trackedFiles) return@forEach
                    if (entry.length() <= MIN_VALID_MP4_BYTES) {
                        runCatching { entry.delete() }
                    } else if (entry.name.startsWith("ShizukuRec_") || entry.name.startsWith("ReplayMerged_")) {
                        val recovered = PendingRecordingSession(
                            sessionId = newSessionId(),
                            kind = PendingSessionKind.CRASH_RECOVERED,
                            singleOrMergedFilePath = abs,
                            suggestedFileName = GallerySaver.generateFileName("CallRec_Recovered"),
                            durationSec = 0L,
                            createdAtMs = entry.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastError = context.tr(
                                "检测到上次未完成保存的录像文件",
                                "Found an unsaved recording file from an earlier session",
                                "偵測到上次未完成儲存的錄影檔案"
                            )
                        )
                        validCurrent.add(recovered)
                        trackedFiles.add(abs)
                        dirty = true
                    }
                }
            }
        }

        // Sweep ONLY stale background transcode temp files when MediaProcessService is idle
        if (!isMediaProcessing) {
            val cutoffMs = System.currentTimeMillis() - 2L * 3600L * 1000L
            context.cacheDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.startsWith("bg_proc_") && f.lastModified() < cutoffMs) {
                    runCatching { f.delete() }
                }
            }
        }

        val sorted = validCurrent.sortedByDescending { it.createdAtMs }
        if (dirty) {
            saveSessionsLocked(context, sorted)
        }
        sorted
    }

    /** Pure JSON codec helpers (also JVM-unit-testable). */
    internal fun serializeSessions(sessions: List<PendingRecordingSession>): String {
        val arr = JSONArray()
        sessions.forEach { s ->
            arr.put(
                JSONObject().apply {
                    put("session_id", s.sessionId)
                    put("kind", s.kind.name)
                    put("replay_dir", s.replayDirPath)
                    put("segments", JSONArray().apply { s.segmentPaths.forEach { put(it) } })
                    put("single_file", s.singleOrMergedFilePath)
                    put("suggested_name", s.suggestedFileName)
                    put("duration_sec", s.durationSec)
                    put("created_at_ms", s.createdAtMs)
                    put("last_error", s.lastError)
                }
            )
        }
        return arr.toString()
    }

    internal fun deserializeSessions(raw: String): List<PendingRecordingSession> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<PendingRecordingSession>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val sid = o.optString("session_id", "").trim()
                if (sid.isEmpty()) continue
                val kind = runCatching {
                    PendingSessionKind.valueOf(o.optString("kind", PendingSessionKind.REPLAY_REVIEW.name))
                }.getOrDefault(PendingSessionKind.REPLAY_REVIEW)
                val segArr = o.optJSONArray("segments") ?: JSONArray()
                val segs = mutableListOf<String>()
                for (j in 0 until segArr.length()) {
                    val p = segArr.optString(j, "")
                    if (p.isNotBlank()) segs.add(p)
                }
                list.add(
                    PendingRecordingSession(
                        sessionId = sid,
                        kind = kind,
                        replayDirPath = o.optString("replay_dir", ""),
                        segmentPaths = segs,
                        singleOrMergedFilePath = o.optString("single_file", ""),
                        suggestedFileName = o.optString("suggested_name", ""),
                        durationSec = o.optLong("duration_sec", 0L),
                        createdAtMs = o.optLong("created_at_ms", 0L),
                        lastError = o.optString("last_error", "")
                    )
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun loadSessionsLocked(context: Context): List<PendingRecordingSession> {
        val raw = sp(context).getString(KEY_SESSIONS_JSON, null) ?: return emptyList()
        return deserializeSessions(raw)
    }

    private fun saveSessionsLocked(context: Context, sessions: List<PendingRecordingSession>) {
        sp(context).edit().putString(KEY_SESSIONS_JSON, serializeSessions(sessions)).apply()
    }

    private fun loadDiscardedDirsLocked(context: Context): Set<String> {
        val raw = sp(context).getString(KEY_DISCARDED_DIRS, null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            val set = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                arr.optString(i, "").takeIf { it.isNotBlank() }?.let { set.add(it) }
            }
            set
        }.getOrDefault(emptySet())
    }

    private fun recordDiscardedDirLocked(context: Context, dirPath: String) {
        val existing = loadDiscardedDirsLocked(context).toMutableList()
        if (dirPath !in existing) existing.add(dirPath)
        val trimmed = existing.takeLast(50)
        sp(context).edit().putString(KEY_DISCARDED_DIRS, JSONArray(trimmed).toString()).apply()
    }
}
