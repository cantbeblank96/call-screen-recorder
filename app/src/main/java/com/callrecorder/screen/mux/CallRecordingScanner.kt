package com.callrecorder.screen.mux

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

data class CandidateCallAudio(
    val file: File,
    val durationMs: Long,
    val estimatedStartMs: Long,
    val estimatedEndMs: Long,
    val overlapMs: Long
)

/**
 * Scans known Chinese OEM system call/app recording directories (including .nomedia folders
 * when All-Files permission is granted) and matches recordings by timestamp overlap.
 */
object CallRecordingScanner {

    private const val PREF_NAME = "call_recorder_prefs"
    private const val KEY_CUSTOM_DIR = "plan_a_custom_dir"

    private val AUDIO_EXTENSIONS = setOf("m4a", "aac", "mp3", "wav", "amr", "3gp", "ogg", "flac")

    private val DEFAULT_RELATIVE_DIRS = listOf(
        // Huawei / Honor
        "Sounds/CallRecord",
        "Sounds",
        // Xiaomi / Redmi (HyperOS / MIUI)
        "MIUI/sound_recorder/app_rec",
        "MIUI/sound_recorder/call_rec",
        "Recordings",
        // OPPO / OnePlus / realme (ColorOS)
        "Music/Recordings/Call Recordings",
        "Recordings/Call Recordings",
        "ColorOS/Recordings",
        // vivo / iQOO (OriginOS)
        "Record/Call",
        "Record/App",
        // Samsung / Generic
        "Recordings/Call",
        "Call"
    )

    private val FILENAME_TS_PATTERNS = listOf(
        Regex("""(20\d{2})(\d{2})(\d{2})[_-]?(\d{2})(\d{2})(\d{2})"""),
        Regex("""(20\d{2})-(\d{2})-(\d{2})[_ -](\d{2})[:-](\d{2})[:-](\d{2})""")
    )

    fun getCustomDir(context: Context): String? {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_DIR, null)
            ?.takeIf { it.isNotBlank() }
    }

    fun setCustomDir(context: Context, path: String?) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CUSTOM_DIR, path?.trim())
            .apply()
    }

    fun getExistingScanDirs(context: Context): List<File> {
        val root = Environment.getExternalStorageDirectory()
        val dirs = LinkedHashSet<File>()
        getCustomDir(context)?.let { custom ->
            val f = File(custom)
            if (f.exists() && f.isDirectory) dirs.add(f)
        }
        for (rel in DEFAULT_RELATIVE_DIRS) {
            val f = File(root, rel)
            if (f.exists() && f.isDirectory) dirs.add(f)
        }
        return dirs.toList()
    }

    /**
     * Finds system call recordings whose time interval overlaps [videoStartMs, videoEndMs],
     * sorted by longest overlap first.
     */
    fun findMatchingRecordings(
        context: Context,
        videoStartMs: Long,
        videoEndMs: Long
    ): List<CandidateCallAudio> {
        val dirs = getExistingScanDirs(context)
        val candidates = mutableListOf<CandidateCallAudio>()
        // Consider files modified between (videoStart - 15s) and (videoEnd + 10min)
        val minMod = videoStartMs - 15_000L
        val maxMod = videoEndMs + 10 * 60_000L

        for (dir in dirs) {
            val files = dir.listFiles() ?: continue
            for (f in files) {
                if (!f.isFile || f.length() < 1024) continue
                val ext = f.extension.lowercase(Locale.US)
                if (ext !in AUDIO_EXTENSIONS) continue

                val mod = f.lastModified()
                if (mod < minMod || mod > maxMod) continue

                val durMs = readAudioDurationMs(f)
                if (durMs <= 0L) continue

                val parsedStart = parseTimestampFromFilename(f.name)
                val estStart = parsedStart ?: (mod - durMs)
                val estEnd = estStart + durMs

                val overlap = minOf(videoEndMs, estEnd) - maxOf(videoStartMs, estStart)
                if (overlap > -15_000L) {
                    candidates.add(
                        CandidateCallAudio(
                            file = f,
                            durationMs = durMs,
                            estimatedStartMs = estStart,
                            estimatedEndMs = estEnd,
                            overlapMs = overlap
                        )
                    )
                }
            }
        }
        return candidates.sortedByDescending { it.overlapMs }
    }

    fun listRecentRecordings(context: Context, limit: Int = 15): List<File> {
        val all = mutableListOf<File>()
        for (dir in getExistingScanDirs(context)) {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.length() > 1024 && f.extension.lowercase(Locale.US) in AUDIO_EXTENSIONS) {
                    all.add(f)
                }
            }
        }
        return all.sortedByDescending { it.lastModified() }.take(limit)
    }

    fun readAudioDurationMs(file: File): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            try {
                mmr.release()
            } catch (_: Throwable) {
            }
        }
    }

    fun parseTimestampFromFilename(fileName: String): Long? {
        for (regex in FILENAME_TS_PATTERNS) {
            val match = regex.find(fileName) ?: continue
            val (y, mo, d, h, mi, s) = match.destructured
            val normalized = "$y$mo$d$h$mi$s"
            return try {
                SimpleDateFormat("yyyyMMddHHmmss", Locale.US).parse(normalized)?.time
            } catch (_: Throwable) {
                null
            }
        }
        return null
    }
}
