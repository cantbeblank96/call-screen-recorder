package com.callrecorder.screen.recorder

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SavedVideoItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val dateAddedSec: Long,
    val durationMs: Long,
    val relativePath: String = "Movies/CallScreenRecorder/",
    val resolution: String = ""
) {
    fun getLocalAbsolutePath(): String {
        val rel = relativePath.trim('/')
        return "/storage/emulated/0/$rel/$displayName"
    }
}

object GallerySaver {

    fun getCurrentRelativeDir(context: Context): String = AppSettings.getSaveRelativeDir(context)

    fun generateFileName(prefix: String): String {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "${prefix}_$ts.mp4"
    }

    fun saveVideoToGallery(context: Context, sourceFile: File, displayName: String): Uri? {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return null
        val targetDir = getCurrentRelativeDir(context)
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, targetDir)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }

        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            uri
        } catch (_: Throwable) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Throwable) {
            }
            null
        }
    }

    fun saveAudioToMusic(context: Context, sourceFile: File, displayName: String): Uri? {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return null
        val targetDir = "Music/CallScreenRecorder"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, targetDir)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            uri
        } catch (_: Throwable) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Throwable) {
            }
            null
        }
    }

    fun listSavedVideos(context: Context, limit: Int = 100): List<SavedVideoItem> {
        val result = mutableListOf<SavedVideoItem>()
        val knownDirs = AppSettings.getKnownSaveDirs(context).toList()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.RELATIVE_PATH,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT
        )
        val selection = knownDirs.joinToString(" OR ") { "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?" }
        val selectionArgs = knownDirs.map { "%${it.trim('/')}%" }.toTypedArray()
        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"

        try {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val relCol = cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                val wCol = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
                val hCol = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                while (cursor.moveToNext() && result.size < limit) {
                    val id = cursor.getLong(idCol)
                    val uri = Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id.toString())
                    val rel = if (relCol >= 0) cursor.getString(relCol) ?: "Movies/CallScreenRecorder/" else "Movies/CallScreenRecorder/"
                    val w = if (wCol >= 0) cursor.getInt(wCol) else 0
                    val h = if (hCol >= 0) cursor.getInt(hCol) else 0
                    val resStr = if (w > 0 && h > 0) "${w}x${h}" else ""
                    result.add(
                        SavedVideoItem(
                            id = id,
                            uri = uri,
                            displayName = cursor.getString(nameCol) ?: "video.mp4",
                            sizeBytes = cursor.getLong(sizeCol),
                            dateAddedSec = cursor.getLong(dateCol),
                            durationMs = cursor.getLong(durCol),
                            relativePath = rel,
                            resolution = resStr
                        )
                    )
                }
            }
        } catch (_: Throwable) {
        }
        return result
    }

    fun deleteVideo(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.delete(uri, null, null) > 0
        } catch (_: Throwable) {
            false
        }
    }

    fun listSavedAudios(context: Context, limit: Int = 150): List<SavedVideoItem> {
        val result = mutableListOf<SavedVideoItem>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.RELATIVE_PATH
        )
        val selection = "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("%Music/CallScreenRecorder%")
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val relCol = cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                while (cursor.moveToNext() && result.size < limit) {
                    val id = cursor.getLong(idCol)
                    val uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
                    val rel = if (relCol >= 0) cursor.getString(relCol) ?: "Music/CallScreenRecorder/" else "Music/CallScreenRecorder/"
                    result.add(
                        SavedVideoItem(
                            id = id,
                            uri = uri,
                            displayName = cursor.getString(nameCol) ?: "audio.m4a",
                            sizeBytes = cursor.getLong(sizeCol),
                            dateAddedSec = cursor.getLong(dateCol),
                            durationMs = cursor.getLong(durCol),
                            relativePath = rel,
                            resolution = ""
                        )
                    )
                }
            }
        } catch (_: Throwable) {
        }
        return result
    }

    fun renameMedia(context: Context, uri: Uri, newBaseName: String, isAudio: Boolean = false): Boolean {
        val ext = if (isAudio) ".m4a" else ".mp4"
        val clean = newBaseName.trim().removeSuffix(".mp4").removeSuffix(".m4a")
        if (clean.isEmpty()) return false
        return try {
            val col = if (isAudio) MediaStore.Audio.Media.DISPLAY_NAME else MediaStore.Video.Media.DISPLAY_NAME
            val values = ContentValues().apply { put(col, "$clean$ext") }
            context.contentResolver.update(uri, values, null, null) > 0
        } catch (_: Throwable) {
            false
        }
    }

    fun renameVideo(context: Context, uri: Uri, newBaseName: String): Boolean {
        val clean = newBaseName.trim().removeSuffix(".mp4")
        if (clean.isEmpty()) return false
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$clean.mp4")
            }
            context.contentResolver.update(uri, values, null, null) > 0
        } catch (_: Throwable) {
            false
        }
    }

    fun getRawVideoDir(context: Context): File {
        return File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir, "raw_videos").apply {
            mkdirs()
        }
    }

    fun listRawVideos(context: Context): List<File> {
        return getRawVideoDir(context).listFiles()
            ?.filter { it.isFile && it.extension.equals("mp4", ignoreCase = true) && it.length() > 1024 }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }
}
