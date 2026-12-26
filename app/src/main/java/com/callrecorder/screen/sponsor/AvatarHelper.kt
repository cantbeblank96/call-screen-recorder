package com.callrecorder.screen.sponsor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * Zero-dependency helper for sponsored users' custom avatars:
 * - Decodes picked gallery images with automatic EXIF rotation (API 29+ ImageDecoder)
 * - Center-crops into a crisp 256x256 square JPEG (~20-35 KB)
 * - Renders circular bitmaps & caches downloaded avatars cleanly on disk + memory
 */
object AvatarHelper {

    private const val TARGET_SIZE_PX = 256
    private const val JPEG_QUALITY = 85
    private val memCache = ConcurrentHashMap<String, Bitmap>()

    fun prepareSquareAvatarJpeg(context: Context, uri: Uri): ByteArray? {
        return try {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val w = info.size.width.coerceAtLeast(1)
                val h = info.size.height.coerceAtLeast(1)
                val minSide = min(w, h)
                if (minSide > TARGET_SIZE_PX * 2) {
                    val scale = (TARGET_SIZE_PX * 2).toFloat() / minSide.toFloat()
                    decoder.setTargetSize(
                        (w * scale).toInt().coerceAtLeast(TARGET_SIZE_PX),
                        (h * scale).toInt().coerceAtLeast(TARGET_SIZE_PX)
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val side = min(decoded.width, decoded.height)
            val left = (decoded.width - side) / 2
            val top = (decoded.height - side) / 2
            val cropped = Bitmap.createBitmap(decoded, left, top, side, side)
            if (cropped != decoded) decoded.recycle()

            val scaled = if (side != TARGET_SIZE_PX) {
                Bitmap.createScaledBitmap(cropped, TARGET_SIZE_PX, TARGET_SIZE_PX, true).also {
                    if (it != cropped) cropped.recycle()
                }
            } else {
                cropped
            }

            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
            scaled.recycle()
            baos.toByteArray()
        } catch (_: Throwable) {
            null
        }
    }

    fun toCircularBitmap(src: Bitmap): Bitmap {
        val size = min(src.width, src.height)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val radius = size / 2f
        canvas.drawCircle(radius, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val left = (src.width - size) / 2
        val top = (src.height - size) / 2
        canvas.drawBitmap(src, Rect(left, top, left + size, top + size), Rect(0, 0, size, size), paint)
        return out
    }

    fun loadCircularAvatar(context: Context, avatarUrlOrPath: String): Bitmap? {
        val clean = avatarUrlOrPath.trim()
        if (clean.isEmpty()) return null
        memCache[clean]?.let { if (!it.isRecycled) return it }

        val fullUrl = if (clean.startsWith("http://") || clean.startsWith("https://")) {
            clean
        } else {
            val base = SponsorManager.getServerBaseUrl(context).trimEnd('/')
            if (base.isEmpty()) return null
            "$base/${clean.trimStart('/')}"
        }

        val cacheKey = clean.substringAfterLast('/').ifBlank { clean.hashCode().toString() }
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val cacheDir = File(context.cacheDir, "avatars").apply { mkdirs() }
        val cacheFile = File(cacheDir, cacheKey)

        val rawBytes: ByteArray? = if (cacheFile.isFile && cacheFile.length() > 32L) {
            runCatching { cacheFile.readBytes() }.getOrNull()
        } else {
            runCatching {
                val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                }
                try {
                    if (conn.responseCode == 200) {
                        val bytes = conn.inputStream.use { it.readBytes() }
                        if (bytes.size in 32..(600 * 1024)) {
                            runCatching { cacheFile.writeBytes(bytes) }
                            bytes
                        } else null
                    } else null
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }

        if (rawBytes == null) return null
        val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
        val circular = toCircularBitmap(bmp)
        if (circular != bmp) bmp.recycle()
        if (memCache.size > 48) memCache.clear()
        memCache[clean] = circular
        return circular
    }
}
