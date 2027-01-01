package com.callrecorder.screen.sponsor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.util.Base64
import com.callrecorder.screen.i18n.tr
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class FeedbackDraft(
    val draftId: String,
    val category: String,
    val content: String,
    val contact: String,
    val localImagePaths: List<String>,
    val savedAtSec: Long,
    val lastBlockReason: String = ""
)

data class CloudFeedbackItem(
    val id: Int,
    val category: String,
    val content: String,
    val imageCount: Int,
    val isSponsor: Boolean = false,
    val priority: Int = 0,
    val hasSystemInfo: Boolean = false,
    val status: String, // "OPEN" | "RESOLVED"
    val adminReply: String,
    val createdAtSec: Long,
    val resolvedAtSec: Long
)

data class FeedbackQuotaState(
    val canSubmitNow: Boolean = true,
    val blockReason: String = "",
    val blockMessage: String = "",
    val weeklyUsed: Int = 0,
    val weeklyLimit: Int = 3,
    val userOpenCount: Int = 0,
    val userOpenLimit: Int = 2,
    val globalOpenCount: Int = 0,
    val globalOpenLimit: Int = 50,
    val minTextLength: Int = 10,
    val maxTextLength: Int = 500,
    val maxImages: Int = 3,
    val isSponsor: Boolean = false,
    val sponsorAmountFen: Long = 0L,
    val myFeedbacks: List<CloudFeedbackItem> = emptyList(),
    val offline: Boolean = false
)

sealed class FeedbackSubmitOutcome {
    data class Success(
        val feedbackId: Int,
        val imageCount: Int,
        val isSponsor: Boolean,
        val hasSystemInfo: Boolean,
        val quota: FeedbackQuotaState?
    ) : FeedbackSubmitOutcome()

    data class BlockedRecommendLocal(
        val reason: String,
        val message: String
    ) : FeedbackSubmitOutcome()

    data class ValidationError(
        val message: String
    ) : FeedbackSubmitOutcome()
}

/**
 * Local draft persistence + compressed image staging + cloud submission client for User Feedback.
 */
object FeedbackStore {

    private const val PREF_NAME = "csr_feedback_drafts_v1"
    private const val KEY_DRAFTS_JSON = "drafts_json"

    const val DEFAULT_MIN_TEXT_LEN = 10
    const val DEFAULT_MAX_TEXT_LEN = 500
    const val DEFAULT_MAX_IMAGES = 3
    private const val MAX_IMAGE_LONG_EDGE = 1280
    private const val TARGET_MAX_IMAGE_BYTES = 700 * 1024

    private fun sp(context: Context) = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private fun draftsRootDir(context: Context): File =
        File(context.filesDir, "feedback_drafts").apply { mkdirs() }

    private fun stagingDir(context: Context): File =
        File(context.filesDir, "feedback_staging").apply { mkdirs() }

    fun getDrafts(context: Context): List<FeedbackDraft> {
        val raw = sp(context).getString(KEY_DRAFTS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<FeedbackDraft>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("draft_id", "").trim()
                if (id.isEmpty()) continue
                val imgsArr = o.optJSONArray("images") ?: JSONArray()
                val imgs = mutableListOf<String>()
                for (j in 0 until imgsArr.length()) {
                    val p = imgsArr.optString(j, "")
                    if (p.isNotEmpty() && File(p).isFile) imgs.add(p)
                }
                list.add(
                    FeedbackDraft(
                        draftId = id,
                        category = o.optString("category", "SUGGESTION"),
                        content = o.optString("content", ""),
                        contact = o.optString("contact", ""),
                        localImagePaths = imgs,
                        savedAtSec = o.optLong("saved_at", 0L),
                        lastBlockReason = o.optString("last_block_reason", "")
                    )
                )
            }
            list.sortedByDescending { it.savedAtSec }
        }.getOrDefault(emptyList())
    }

    fun getDraftCount(context: Context): Int = getDrafts(context).size

    private fun writeDrafts(context: Context, drafts: List<FeedbackDraft>) {
        val arr = JSONArray()
        drafts.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("draft_id", d.draftId)
                    put("category", d.category)
                    put("content", d.content)
                    put("contact", d.contact)
                    put("saved_at", d.savedAtSec)
                    put("last_block_reason", d.lastBlockReason)
                    put("images", JSONArray().apply {
                        d.localImagePaths.forEach { put(it) }
                    })
                }
            )
        }
        sp(context).edit().putString(KEY_DRAFTS_JSON, arr.toString()).apply()
    }

    /**
     * Copies any attached images into persistent `feedback_drafts/<draftId>/` storage and saves/updates the draft.
     */
    fun saveDraft(
        context: Context,
        existingDraftId: String? = null,
        category: String,
        content: String,
        contact: String,
        sourceImagePaths: List<String>,
        lastBlockReason: String = ""
    ): FeedbackDraft {
        val draftId = existingDraftId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString().take(12)
        val draftDir = File(draftsRootDir(context), draftId).apply { mkdirs() }

        // Copy valid source images into draftDir (skip copy if already inside draftDir)
        val savedPaths = mutableListOf<String>()
        sourceImagePaths.take(DEFAULT_MAX_IMAGES).forEachIndexed { idx, srcPath ->
            val srcFile = File(srcPath)
            if (!srcFile.isFile) return@forEachIndexed
            val target = File(draftDir, "draft_img_${idx + 1}.jpg")
            if (srcFile.canonicalPath != target.canonicalPath) {
                runCatching { srcFile.copyTo(target, overwrite = true) }
            }
            if (target.isFile) savedPaths.add(target.absolutePath)
        }
        // Remove orphaned old images in draftDir
        val keptSet = savedPaths.map { File(it).canonicalPath }.toSet()
        draftDir.listFiles()?.forEach { f ->
            if (f.canonicalPath !in keptSet) f.delete()
        }

        val nowSec = System.currentTimeMillis() / 1000L
        val draft = FeedbackDraft(
            draftId = draftId,
            category = category,
            content = content.trim(),
            contact = contact.trim(),
            localImagePaths = savedPaths,
            savedAtSec = nowSec,
            lastBlockReason = lastBlockReason
        )
        val remaining = getDrafts(context).filterNot { it.draftId == draftId }
        writeDrafts(context, listOf(draft) + remaining)
        return draft
    }

    fun deleteDraft(context: Context, draftId: String) {
        val remaining = getDrafts(context).filterNot { it.draftId == draftId }
        writeDrafts(context, remaining)
        runCatching { File(draftsRootDir(context), draftId).deleteRecursively() }
    }

    fun cleanupStagingDir(context: Context) {
        runCatching {
            stagingDir(context).listFiles()?.forEach { it.delete() }
        }
    }

    /**
     * Decodes a user-selected gallery image URI, downscales to <= 1280px long edge, and compresses
     * to JPEG under 700 KB into a temporary staging file.
     */
    fun compressImageUriToStagingFile(context: Context, uri: Uri): File? {
        return runCatching {
            val cr = context.contentResolver
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) return@runCatching null

            var sample = 1
            val maxDim = max(srcW, srcH)
            while (maxDim / (sample * 2) >= MAX_IMAGE_LONG_EDGE) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = cr.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return@runCatching null

            val curMax = max(decoded.width, decoded.height)
            val scaled = if (curMax > MAX_IMAGE_LONG_EDGE) {
                val ratio = MAX_IMAGE_LONG_EDGE.toFloat() / curMax.toFloat()
                val nw = max(1, (decoded.width * ratio).roundToInt())
                val nh = max(1, (decoded.height * ratio).roundToInt())
                Bitmap.createScaledBitmap(decoded, nw, nh, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            var quality = 80
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            while (baos.size() > TARGET_MAX_IMAGE_BYTES && quality > 45) {
                baos.reset()
                quality -= 12
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            }
            scaled.recycle()

            val outFile = File(
                stagingDir(context),
                "img_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.jpg"
            )
            outFile.writeBytes(baos.toByteArray())
            outFile
        }.getOrNull()
    }

    /**
     * Collects purely technical, non-PII system environment details to display transparently
     * to the user before requesting consent to attach them to a feedback report.
     */
    fun collectTransparentSystemInfo(context: Context): LinkedHashMap<String, String> {
        val unknown = context.tr("未知", "Unknown", "未知")
        val map = LinkedHashMap<String, String>()
        map[context.tr("设备品牌与型号", "Device Model", "裝置品牌與型號")] = "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})"
        map[context.tr("Android 版本", "Android Version", "Android 版本")] = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        map[context.tr("系统 ROM / 版本号", "OS Build / ROM", "系統 ROM / 版本號")] = Build.DISPLAY.orEmpty().ifBlank { unknown }
        map[context.tr("安全补丁日期", "Security Patch", "安全性修補日期")] = Build.VERSION.SECURITY_PATCH.orEmpty().ifBlank { unknown }
        map[context.tr("CPU 架构 (ABI)", "CPU ABI", "CPU 架構 (ABI)")] = Build.SUPPORTED_ABIS.joinToString(", ").ifBlank { unknown }

        val dm = context.resources.displayMetrics
        map[context.tr("屏幕分辨率与密度", "Screen", "螢幕解析度與密度")] = "${dm.widthPixels} × ${dm.heightPixels} (${dm.densityDpi} dpi)"

        val pkgInfo = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val verName = pkgInfo?.versionName ?: "1.3.1"
        val verCode = if (Build.VERSION.SDK_INT >= 28) pkgInfo?.longVersionCode ?: 0L else @Suppress("DEPRECATION") (pkgInfo?.versionCode?.toLong() ?: 0L)
        map[context.tr("App 版本", "App Version", "App 版本")] = "v$verName (code $verCode)"
        map[context.tr("系统语言环境", "System Locale", "系統語言環境")] = Locale.getDefault().toLanguageTag()

        val freeGbText = runCatching {
            val stat = StatFs(Environment.getDataDirectory().path)
            val freeGb = stat.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
            String.format(Locale.US, "%.2f GB", freeGb)
        }.getOrDefault(unknown)
        map[context.tr("内部剩余存储空间", "Free Storage", "內部剩餘儲存空間")] = freeGbText

        val shizukuText = runCatching {
            val binderAlive = Shizuku.pingBinder()
            when {
                !binderAlive -> context.tr("未启动 / 未连接", "Not running", "未啟動 / 未連線")
                Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED ->
                    context.tr("运行中且已授权", "Running & authorized", "執行中且已授權")
                else -> context.tr("运行中（未授权本应用）", "Running (unauthorized)", "執行中（未授權本應用）")
            }
        }.getOrDefault(context.tr("未检测", "Unavailable", "未偵測"))
        map[context.tr("Shizuku 引擎状态", "Shizuku Status", "Shizuku 引擎狀態")] = shizukuText
        return map
    }

    // -----------------------------------------------------------------------
    // Cloud API Calls
    // -----------------------------------------------------------------------
    fun fetchQuotaAndHistory(context: Context): FeedbackQuotaState {
        return fetchQuotaOnce(context, allowFailover = true)
    }

    private fun fetchQuotaOnce(context: Context, allowFailover: Boolean): FeedbackQuotaState {
        return try {
            val base = EndpointResolver.resolveActiveEndpoint(context, forceRefresh = !allowFailover)
            if (base.isEmpty()) {
                return FeedbackQuotaState(
                    canSubmitNow = false,
                    blockReason = "network_error",
                    blockMessage = context.tr(
                        "暂未连接到云端服务器，您可先将反馈暂存到本地草稿。",
                        "Server unavailable. Save as a local draft for now.",
                        "暫未連線到雲端伺服器，可先暫存至本機草稿。"
                    ),
                    offline = true
                )
            }
            val devHash = URLEncoder.encode(SponsorManager.getAnonymousDeviceHash(context), "UTF-8")
            val conn = (URL("$base/api/feedback/quota?device_hash=$devHash").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 8000
                SponsorManager.getSessionToken(context)?.let {
                    setRequestProperty("Authorization", "Bearer $it")
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
            conn.disconnect()
            if (code !in 200..299 || body.isBlank()) {
                return FeedbackQuotaState(
                    canSubmitNow = false,
                    blockReason = "network_error",
                    blockMessage = context.tr(
                        "无法获取服务器反馈配额（HTTP $code），可先暂存到本地草稿。",
                        "Failed to load quota (HTTP $code). Save as a local draft for now.",
                        "無法取得伺服器回饋配額（HTTP $code），可先暫存至本機草稿。"
                    ),
                    offline = true
                )
            }
            parseQuotaJson(JSONObject(body))
        } catch (_: Throwable) {
            if (allowFailover) {
                EndpointResolver.invalidateCache(context)
                return fetchQuotaOnce(context, allowFailover = false)
            }
            FeedbackQuotaState(
                canSubmitNow = false,
                blockReason = "network_error",
                blockMessage = context.tr(
                    "当前网络不可用或服务器暂不可达，您可先将反馈暂存到本地草稿，联网后再一键提交。",
                    "Network unavailable. Save as a local draft and submit when online.",
                    "目前網路不可用或伺服器無法連線，可先存為本機草稿，連線後再一鍵提交。"
                ),
                offline = true
            )
        }
    }

    fun submitFeedback(
        context: Context,
        category: String,
        content: String,
        contact: String,
        imagePaths: List<String>,
        includeSystemInfo: Boolean = false,
        systemInfoMap: Map<String, String>? = null
    ): FeedbackSubmitOutcome {
        return submitFeedbackOnce(
            context, category, content, contact, imagePaths, includeSystemInfo, systemInfoMap, allowFailover = true
        )
    }

    private fun submitFeedbackOnce(
        context: Context,
        category: String,
        content: String,
        contact: String,
        imagePaths: List<String>,
        includeSystemInfo: Boolean,
        systemInfoMap: Map<String, String>?,
        allowFailover: Boolean
    ): FeedbackSubmitOutcome {
        return try {
            val base = EndpointResolver.resolveActiveEndpoint(context, forceRefresh = !allowFailover)
            if (base.isEmpty()) {
                return FeedbackSubmitOutcome.BlockedRecommendLocal(
                    reason = "network_error",
                    message = context.tr(
                        "当前无法连接云端服务器，建议先暂存到本地草稿，稍后再一键提交。",
                        "Server unavailable. Save as a local draft and try again later.",
                        "目前無法連線至雲端伺服器，建議先存為本機草稿，稍後再試。"
                    )
                )
            }
            val appVer = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
            }.getOrDefault("")

            val imagesArr = JSONArray()
            imagePaths.take(DEFAULT_MAX_IMAGES).forEach { path ->
                val f = File(path)
                if (f.isFile) {
                    val b64 = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
                    imagesArr.put(b64)
                }
            }

            val payload = JSONObject().apply {
                put("device_hash", SponsorManager.getAnonymousDeviceHash(context))
                put("device_name", if (includeSystemInfo) SponsorManager.getDeviceDisplayName() else "")
                put("app_version", appVer)
                put("category", category)
                put("content", content.trim())
                put("contact", contact.trim())
                put("images_b64", imagesArr)
                put("include_system_info", includeSystemInfo)
                if (includeSystemInfo && !systemInfoMap.isNullOrEmpty()) {
                    put("system_info", JSONObject().apply {
                        systemInfoMap.forEach { (k, v) -> put(k, v) }
                    })
                }
            }

            val conn = (URL("$base/api/feedback/submit").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                SponsorManager.getSessionToken(context)?.let {
                    setRequestProperty("Authorization", "Bearer $it")
                }
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
            conn.disconnect()

            val json = runCatching { JSONObject(body) }.getOrNull()
            if (code in 200..299 && json != null && json.optBoolean("ok", false)) {
                val quotaObj = json.optJSONObject("quota")
                return FeedbackSubmitOutcome.Success(
                    feedbackId = json.optInt("feedback_id", 0),
                    imageCount = json.optInt("image_count", 0),
                    isSponsor = json.optBoolean("is_sponsor", false),
                    hasSystemInfo = json.optBoolean("has_system_info", false),
                    quota = quotaObj?.let { parseQuotaJson(it) }
                )
            }

            // Extract FastAPI detail (can be JSONObject {"reason":..., "message":...} or String)
            val detailObj = json?.optJSONObject("detail")
            val detailStr = json?.optString("detail", "") ?: ""
            val reason = detailObj?.optString("reason", "") ?: ""
            val msg = detailObj?.optString("message", "")?.takeIf { it.isNotBlank() }
                ?: detailStr.takeIf { it.isNotBlank() }
                ?: context.tr("提交失败（HTTP $code）", "Submission failed (HTTP $code)", "提交失敗（HTTP $code）")

            when {
                code == 409 || code == 429 || reason in setOf(
                    "server_backlog_full",
                    "user_unresolved_limit",
                    "weekly_quota_exceeded"
                ) -> FeedbackSubmitOutcome.BlockedRecommendLocal(
                    reason = reason.ifEmpty { if (code == 429) "weekly_quota_exceeded" else "backlog_blocked" },
                    message = msg
                )
                code == 400 -> FeedbackSubmitOutcome.ValidationError(msg)
                else -> FeedbackSubmitOutcome.BlockedRecommendLocal(
                    reason = "server_error",
                    message = context.tr(
                        "$msg\n建议先暂存到本地草稿，稍后再试。",
                        "$msg\nSave as a local draft and try again later.",
                        "$msg\n建議先存為本機草稿，稍後再試。"
                    )
                )
            }
        } catch (t: Throwable) {
            if (allowFailover) {
                EndpointResolver.invalidateCache(context)
                return submitFeedbackOnce(
                    context, category, content, contact, imagePaths, includeSystemInfo, systemInfoMap, allowFailover = false
                )
            }
            val errDetail = t.message ?: context.tr("无法连接服务器", "server unreachable", "無法連線伺服器")
            FeedbackSubmitOutcome.BlockedRecommendLocal(
                reason = "network_error",
                message = context.tr(
                    "网络请求失败（$errDetail），建议先暂存到本地草稿，联网后再一键提交！",
                    "Network error ($errDetail). Save as a local draft and submit later.",
                    "網路請求失敗（$errDetail），建議先存為本機草稿，連線後再一鍵提交！"
                )
            )
        }
    }

    private fun parseQuotaJson(o: JSONObject): FeedbackQuotaState {
        val list = mutableListOf<CloudFeedbackItem>()
        val arr = o.optJSONArray("my_feedbacks") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            list.add(
                CloudFeedbackItem(
                    id = f.optInt("id", 0),
                    category = f.optString("category", "OTHER"),
                    content = f.optString("content", ""),
                    imageCount = f.optInt("image_count", 0),
                    isSponsor = f.optBoolean("is_sponsor", false),
                    priority = f.optInt("priority", 0),
                    hasSystemInfo = f.optBoolean("has_system_info", false),
                    status = f.optString("status", "OPEN"),
                    adminReply = f.optString("admin_reply", ""),
                    createdAtSec = f.optLong("created_at", 0L),
                    resolvedAtSec = f.optLong("resolved_at", 0L)
                )
            )
        }
        return FeedbackQuotaState(
            canSubmitNow = o.optBoolean("can_submit_now", true),
            blockReason = o.optString("block_reason", ""),
            blockMessage = o.optString("block_message", ""),
            weeklyUsed = o.optInt("weekly_used", 0),
            weeklyLimit = o.optInt("weekly_limit", 3),
            userOpenCount = o.optInt("user_open_count", 0),
            userOpenLimit = o.optInt("user_open_limit", 2),
            globalOpenCount = o.optInt("global_open_count", 0),
            globalOpenLimit = o.optInt("global_open_limit", 50),
            minTextLength = o.optInt("min_text_length", DEFAULT_MIN_TEXT_LEN),
            maxTextLength = o.optInt("max_text_length", DEFAULT_MAX_TEXT_LEN),
            maxImages = o.optInt("max_images", DEFAULT_MAX_IMAGES),
            isSponsor = o.optBoolean("is_sponsor", false),
            sponsorAmountFen = o.optLong("sponsor_amount_fen", 0L),
            myFeedbacks = list,
            offline = false
        )
    }

    fun categoryLabel(category: String): String = when (category.uppercase()) {
        "BUG" -> "🐛 Bug 反馈"
        "SUGGESTION" -> "💡 功能建议"
        "UX" -> "🎨 体验优化"
        else -> "❓ 其他"
    }

    fun categoryLabel(context: Context, category: String): String = when (category.uppercase()) {
        "BUG" -> context.tr("🐛 Bug 反馈", "🐛 Bug Report", "🐛 Bug 回報")
        "SUGGESTION" -> context.tr("💡 功能建议", "💡 Feature Idea", "💡 功能建議")
        "UX" -> context.tr("🎨 体验优化", "🎨 UX Improvement", "🎨 體驗優化")
        else -> context.tr("❓ 其他", "❓ Other", "❓ 其他")
    }
}
