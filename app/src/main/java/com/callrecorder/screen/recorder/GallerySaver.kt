package com.callrecorder.screen.recorder

import android.app.PendingIntent
import android.app.RecoverableSecurityException
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.callrecorder.screen.i18n.tr
import java.io.File
import java.io.FileInputStream
import java.io.IOException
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

    data class MediaQueryResult(
        val items: List<SavedVideoItem>,
        val succeeded: Boolean,
        val truncated: Boolean = false
    )

    fun saveVideoToGallery(context: Context, sourceFile: File, displayName: String): Uri? {
        val expectedBytes = sourceFile.length()
        if (!sourceFile.exists() || expectedBytes <= 0L) return null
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
            val out = resolver.openOutputStream(uri)
                ?: throw IOException("MediaStore openOutputStream returned null")
            var copiedBytes = 0L
            out.use { outputStream ->
                FileInputStream(sourceFile).use { input ->
                    copiedBytes = input.copyTo(outputStream, bufferSize = 64 * 1024)
                    outputStream.flush()
                }
            }
            if (copiedBytes != expectedBytes) {
                throw IOException("Incomplete write: copied=$copiedBytes expected=$expectedBytes")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                val updated = resolver.update(uri, done, null, null)
                if (updated <= 0) {
                    throw IOException("Failed to publish MediaStore video (IS_PENDING=0 returned $updated)")
                }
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
        val expectedBytes = sourceFile.length()
        if (!sourceFile.exists() || expectedBytes <= 0L) return null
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
            val out = resolver.openOutputStream(uri)
                ?: throw IOException("MediaStore audio openOutputStream returned null")
            var copiedBytes = 0L
            out.use { outputStream ->
                FileInputStream(sourceFile).use { input ->
                    copiedBytes = input.copyTo(outputStream, bufferSize = 64 * 1024)
                    outputStream.flush()
                }
            }
            if (copiedBytes != expectedBytes) {
                throw IOException("Incomplete audio write: copied=$copiedBytes expected=$expectedBytes")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                val updated = resolver.update(uri, done, null, null)
                if (updated <= 0) {
                    throw IOException("Failed to publish MediaStore audio")
                }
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

    fun querySavedVideos(context: Context, limit: Int = Int.MAX_VALUE): MediaQueryResult {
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

        return try {
            var truncated = false
            val cursor = context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            ) ?: return MediaQueryResult(emptyList(), succeeded = false)

            cursor.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val dateCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val relCol = c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                val wCol = c.getColumnIndex(MediaStore.Video.Media.WIDTH)
                val hCol = c.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                while (c.moveToNext()) {
                    if (result.size >= limit) {
                        truncated = true
                        break
                    }
                    val id = c.getLong(idCol)
                    val uri = Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id.toString())
                    val rel = if (relCol >= 0) c.getString(relCol) ?: "Movies/CallScreenRecorder/" else "Movies/CallScreenRecorder/"
                    val w = if (wCol >= 0) c.getInt(wCol) else 0
                    val h = if (hCol >= 0) c.getInt(hCol) else 0
                    val resStr = if (w > 0 && h > 0) "${w}x${h}" else ""
                    result.add(
                        SavedVideoItem(
                            id = id,
                            uri = uri,
                            displayName = c.getString(nameCol) ?: "video.mp4",
                            sizeBytes = c.getLong(sizeCol),
                            dateAddedSec = c.getLong(dateCol),
                            durationMs = c.getLong(durCol),
                            relativePath = rel,
                            resolution = resStr
                        )
                    )
                }
            }
            MediaQueryResult(result, succeeded = true, truncated = truncated)
        } catch (_: Throwable) {
            MediaQueryResult(emptyList(), succeeded = false)
        }
    }

    fun listSavedVideos(context: Context, limit: Int = Int.MAX_VALUE): List<SavedVideoItem> =
        querySavedVideos(context, limit).items

    /**
     * Explicitly checks if a single MediaStore row still exists.
     * Returns true if present, false if definitively absent, or null if query failed/restricted.
     */
    fun existsInMediaStore(context: Context, mediaStoreId: Long, isAudio: Boolean): Boolean? {
        val baseUri = if (isAudio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val colId = if (isAudio) MediaStore.Audio.Media._ID else MediaStore.Video.Media._ID
        return try {
            val cursor = context.contentResolver.query(
                baseUri,
                arrayOf(colId),
                "$colId = ?",
                arrayOf(mediaStoreId.toString()),
                null
            ) ?: return null
            cursor.use { it.moveToFirst() }
        } catch (_: Throwable) {
            null
        }
    }

    fun deleteVideo(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.delete(uri, null, null) > 0
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Attempts to delete a MediaStore item; on Android 10+ Scoped Storage ownership mismatch
     * (e.g. after reinstall), returns the system consent IntentSender instead of failing silently.
     */
    fun tryDeleteOrRequestConsent(context: Context, uri: Uri): Pair<Boolean, IntentSender?> {
        return try {
            val ok = context.contentResolver.delete(uri, null, null) > 0
            if (ok) return true to null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pi: PendingIntent = MediaStore.createDeleteRequest(context.contentResolver, listOf(uri))
                false to pi.intentSender
            } else {
                false to null
            }
        } catch (rse: RecoverableSecurityException) {
            false to rse.userAction.actionIntent.intentSender
        } catch (_: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    false to MediaStore.createDeleteRequest(context.contentResolver, listOf(uri)).intentSender
                }.getOrDefault(false to null)
            } else {
                false to null
            }
        } catch (_: Throwable) {
            false to null
        }
    }

    fun querySavedAudios(context: Context, limit: Int = Int.MAX_VALUE): MediaQueryResult {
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
        return try {
            var truncated = false
            val cursor = context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            ) ?: return MediaQueryResult(emptyList(), succeeded = false)

            cursor.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val dateCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val relCol = c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                while (c.moveToNext()) {
                    if (result.size >= limit) {
                        truncated = true
                        break
                    }
                    val id = c.getLong(idCol)
                    val uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
                    val rel = if (relCol >= 0) c.getString(relCol) ?: "Music/CallScreenRecorder/" else "Music/CallScreenRecorder/"
                    result.add(
                        SavedVideoItem(
                            id = id,
                            uri = uri,
                            displayName = c.getString(nameCol) ?: "audio.m4a",
                            sizeBytes = c.getLong(sizeCol),
                            dateAddedSec = c.getLong(dateCol),
                            durationMs = c.getLong(durCol),
                            relativePath = rel,
                            resolution = ""
                        )
                    )
                }
            }
            MediaQueryResult(result, succeeded = true, truncated = truncated)
        } catch (_: Throwable) {
            MediaQueryResult(emptyList(), succeeded = false)
        }
    }

    fun listSavedAudios(context: Context, limit: Int = Int.MAX_VALUE): List<SavedVideoItem> =
        querySavedAudios(context, limit).items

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

    enum class MigrationStatus {
        MIGRATED_OK,
        COPIED_OLD_KEEP,
        FAILED
    }

    data class VideoMigrationResult(
        val ok: Boolean,
        val status: MigrationStatus = if (ok) MigrationStatus.MIGRATED_OK else MigrationStatus.FAILED,
        val newMediaStoreId: Long = -1L,
        val newUri: Uri? = null,
        val error: String = ""
    )

    fun listVideosNotInDir(context: Context, targetRelativeDir: String): List<SavedVideoItem> {
        val normTarget = targetRelativeDir.trim().trim('/')
        return querySavedVideos(context, Int.MAX_VALUE).items.filter { item ->
            !item.relativePath.trim().trim('/').equals(normTarget, ignoreCase = true)
        }
    }

    /**
     * Migrates a single MediaStore video into [targetRelativeDir] (e.g. "DCIM/CallScreenRecorder").
     * Prefers Android 10+ atomic RELATIVE_PATH update (instant, zero extra disk space, preserves ID);
     * falls back to verified byte-count copy -> publish -> delete old row.
     */
    fun migrateVideoToDir(context: Context, item: SavedVideoItem, targetRelativeDir: String): VideoMigrationResult {
        val cleanDir = targetRelativeDir.trim().trim('/')
        val resolver = context.contentResolver

        // 1. Atomic in-place MediaStore RELATIVE_PATH move (Android 10+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "$cleanDir/")
                }
                val updated = resolver.update(item.uri, values, null, null)
                if (updated > 0) {
                    return VideoMigrationResult(
                        ok = true,
                        status = MigrationStatus.MIGRATED_OK,
                        newMediaStoreId = item.id,
                        newUri = item.uri
                    )
                }
            } catch (_: Throwable) {
                // Fall through to verified copy-then-delete
            }
        }

        // 2. Fallback: stream copy into new MediaStore row, verify byte count & publish, then delete old row
        var newUri: Uri? = null
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, item.displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "$cleanDir/")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            newUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return VideoMigrationResult(
                    false,
                    MigrationStatus.FAILED,
                    error = context.tr("无法在目标目录创建媒体记录", "Failed to create media entry in target folder", "無法在目標目錄建立媒體紀錄")
                )

            val input = resolver.openInputStream(item.uri)
                ?: throw IOException(context.tr("无法打开原视频读取流", "Failed to open source video stream", "無法開啟原影片讀取串流"))
            val out = resolver.openOutputStream(newUri)
                ?: throw IOException(context.tr("无法打开目标目录写入流", "Failed to open target output stream", "無法開啟目標目錄寫入串流"))

            var copiedBytes = 0L
            input.use { inp ->
                out.use { outputStream ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        val r = inp.read(buf)
                        if (r < 0) break
                        outputStream.write(buf, 0, r)
                        copiedBytes += r
                    }
                    outputStream.flush()
                }
            }
            val expectedSize = item.sizeBytes
            if (copiedBytes <= 0L || (expectedSize > 0L && copiedBytes != expectedSize)) {
                throw IOException(
                    context.tr(
                        "复制不完整（copied=$copiedBytes, expected=$expectedSize）",
                        "Incomplete copy (copied=$copiedBytes, expected=$expectedSize)",
                        "複製不完整（copied=$copiedBytes, expected=$expectedSize）"
                    )
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val pub = resolver.update(
                    newUri,
                    ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) },
                    null,
                    null
                )
                if (pub <= 0) {
                    throw IOException(context.tr("发布目标视频记录失败", "Failed to publish target video entry", "發布目標影片紀錄失敗"))
                }
            }
            val oldDeleted = runCatching { resolver.delete(item.uri, null, null) > 0 }.getOrDefault(false)
            val newId = runCatching { android.content.ContentUris.parseId(newUri) }.getOrDefault(-1L)
            VideoMigrationResult(
                ok = true,
                status = if (oldDeleted) MigrationStatus.MIGRATED_OK else MigrationStatus.COPIED_OLD_KEEP,
                newMediaStoreId = newId,
                newUri = newUri
            )
        } catch (t: Throwable) {
            if (newUri != null) {
                runCatching { resolver.delete(newUri, null, null) }
            }
            VideoMigrationResult(
                false,
                MigrationStatus.FAILED,
                error = t.message ?: context.tr("迁移失败", "Migration failed", "遷移失敗")
            )
        }
    }
}
