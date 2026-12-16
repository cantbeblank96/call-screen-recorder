package com.callrecorder.screen.sponsor

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

data class LeaderboardEntry(
    val rank: Int,
    val nickname: String,
    val totalAmountYuan: Double,
    val totalAmountFen: Long,
    val level: Int,
    val levelTitle: String
)

data class LeaderboardResponse(
    val totalSupporters: Int,
    val leaderboard: List<LeaderboardEntry>
)

data class SponsorHistoryRecord(
    val timestampSec: Long,
    val maskedCode: String,
    val tier: String,
    val amountFen: Long,
    val cumulativeAfterFen: Long,
    val source: String = "local"
)

data class MilestoneBadge(
    val level: Int,
    val requiredFen: Long,
    val emoji: String,
    val title: String,
    val effectName: String
)

data class RemoteSponsorCard(
    val enabled: Boolean,
    val monthlyCap: Int,
    val countdownSec: Int,
    val title: String,
    val body: String,
    val actionText: String,
    val actionUrl: String,
    val afdianUrl: String,
    val totalSupporters: Int = 0,
    val topSponsors: List<LeaderboardEntry> = emptyList()
)

data class SupporterStatus(
    val isSupporter: Boolean,
    val tier: String = "",
    val tierLabel: String = "",
    val expiresAtSec: Long = 0L,
    val maskedCode: String = "",
    val totalAmountFen: Long = 0L,
    val celebrationLevel: Int = 0,
    val levelTitle: String = "暖心支持者",
    val nickname: String = "热心朋友"
)

/**
 * Manages:
 * 1. Anonymous irreversible device hash (SHA-256 of ANDROID_ID — no phone number or PII)
 * 2. Monthly sponsor splash view cap (at most 4 views per calendar month)
 * 3. Offline ECDSA P-256 verification of signed license tokens issued by the self-hosted server
 * 4. Cumulative sponsorship accounting (fen precision), escalating celebration tiers, and leaderboard API
 */
object SponsorManager {

    const val LIFETIME_THRESHOLD_FEN = 1000L // ¥10.00 cumulative unlocks Lifetime

    private const val PREF_NAME = "call_recorder_sponsor_prefs"
    private const val KEY_SERVER_URL = "custom_server_url"
    private const val KEY_LICENSE_TOKEN = "license_token"
    private const val KEY_LOCAL_NICKNAME = "local_nickname"
    private const val KEY_LOCAL_HISTORY = "local_sponsor_history_json"
    private const val KEY_VIEW_MONTH = "sponsor_view_month"
    private const val KEY_VIEW_COUNT = "sponsor_view_count"

    val MILESTONE_BADGES: List<MilestoneBadge> = listOf(
        MilestoneBadge(0, 100L, "🍬", "甜蜜初遇", "甜蜜糖果派对"),
        MilestoneBadge(1, 1000L, "☕", "永恒咖啡", "黄金咖啡时光"),
        MilestoneBadge(2, 2000L, "🎇", "璀璨星光", "极光霓虹烟花"),
        MilestoneBadge(3, 4000L, "☄️", "炽焰流星", "雷电流星风暴"),
        MilestoneBadge(4, 8000L, "👑", "皇冠超新星", "皇冠银河超新星"),
        MilestoneBadge(5, 16000L, "🌌", "宇宙传奇", "曲速星门传奇")
    )

    private fun sp(context: Context) = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getServerBaseUrl(context: Context): String {
        val custom = sp(context).getString(KEY_SERVER_URL, null)?.trim()
        val chosen = if (!custom.isNullOrEmpty()) custom else SponsorConfig.DEFAULT_SERVER_BASE_URL
        return chosen.trimEnd('/')
    }

    fun setCustomServerBaseUrl(context: Context, url: String?) {
        sp(context).edit().putString(KEY_SERVER_URL, url?.trim()?.trimEnd('/') ?: "").apply()
    }

    fun getLocalNickname(context: Context): String {
        return sp(context).getString(KEY_LOCAL_NICKNAME, null)?.takeIf { it.isNotBlank() } ?: "热心朋友"
    }

    fun saveLocalNickname(context: Context, nickname: String) {
        val clean = nickname.trim().take(20)
        if (clean.isNotEmpty()) {
            sp(context).edit().putString(KEY_LOCAL_NICKNAME, clean).apply()
        }
    }

    @SuppressLint("HardwareIds")
    fun getAnonymousDeviceHash(context: Context): String {
        val rawId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
        val digest = MessageDigest.getInstance("SHA-256").digest("csr-v1:$rawId".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    fun computeCelebrationLevel(totalAmountFen: Long): Int {
        if (totalAmountFen < LIFETIME_THRESHOLD_FEN) return 0
        val ratio = (totalAmountFen.toDouble() / LIFETIME_THRESHOLD_FEN.toDouble()).coerceAtLeast(1.0)
        return 1 + floor(ln(ratio) / ln(2.0)).toInt()
    }

    fun levelTitle(level: Int): String = when {
        level <= 0 -> "暖心支持者"
        level == 1 -> "永久咖啡大佬"
        level == 2 -> "璀璨星光大佬"
        level == 3 -> "炽焰传说大佬"
        level == 4 -> "皇冠荣耀大佬"
        else -> "宇宙传奇大佬"
    }

    fun nextMilestoneFen(totalAmountFen: Long): Long {
        if (totalAmountFen < LIFETIME_THRESHOLD_FEN) return LIFETIME_THRESHOLD_FEN
        val currentLevel = computeCelebrationLevel(totalAmountFen)
        return (LIFETIME_THRESHOLD_FEN * 2.0.pow(currentLevel.toDouble())).toLong()
    }

    fun formatYuan(fen: Long): String {
        return if (fen % 100L == 0L) {
            "¥${fen / 100L}"
        } else {
            "¥${"%.2f".format(Locale.US, fen / 100.0)}"
        }
    }

    fun getCurrentYearMonth(): String {
        return SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
    }

    fun getMonthlyViewCount(context: Context): Int {
        val prefs = sp(context)
        val savedMonth = prefs.getString(KEY_VIEW_MONTH, "")
        val curMonth = getCurrentYearMonth()
        if (savedMonth != curMonth) return 0
        return prefs.getInt(KEY_VIEW_COUNT, 0).coerceAtLeast(0)
    }

    fun recordSponsorView(context: Context): Int {
        val curMonth = getCurrentYearMonth()
        val nextCount = getMonthlyViewCount(context) + 1
        sp(context).edit()
            .putString(KEY_VIEW_MONTH, curMonth)
            .putInt(KEY_VIEW_COUNT, nextCount)
            .apply()
        return nextCount
    }

    fun defaultPreviewCard(): RemoteSponsorCard {
        return RemoteSponsorCard(
            enabled = true,
            monthlyCap = SponsorConfig.DEFAULT_MONTHLY_CAP,
            countdownSec = SponsorConfig.DEFAULT_COUNTDOWN_SEC,
            title = "感谢使用通话录屏助手",
            body = "本软件核心功能全部免费且开源，绝不接入任何第三方流氓广告 SDK，也不上传任何通话音频或个人隐私。\n\n" +
                "每个自然月最多展示 4 次赞助提示页，看满 4 次本月不再打扰；点击本卡片可直接前往支持作者（吃颗糖 ¥1 / 吃面包 ¥3 / 喝咖啡 ¥10 累计满 ¥10 永久免打扰）。",
            actionText = "点击卡片前往赞助支持（¥1 起）",
            actionUrl = SponsorConfig.DEFAULT_AFDIAN_URL,
            afdianUrl = SponsorConfig.DEFAULT_AFDIAN_URL,
            totalSupporters = 3,
            topSponsors = listOf(
                LeaderboardEntry(1, "（预览示例）咖啡大佬", 40.0, 4000L, 3, levelTitle(3)),
                LeaderboardEntry(2, "（预览示例）星光支持者", 20.0, 2000L, 2, levelTitle(2)),
                LeaderboardEntry(3, "（预览示例）热心朋友", 10.0, 1000L, 1, levelTitle(1))
            )
        )
    }

    private fun parseLeaderboardArray(arr: JSONArray?): List<LeaderboardEntry> {
        if (arr == null) return emptyList()
        val list = mutableListOf<LeaderboardEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val fen = o.optLong("total_amount_fen", 0L)
            val lvl = o.optInt("level", computeCelebrationLevel(fen))
            list.add(
                LeaderboardEntry(
                    rank = o.optInt("rank", i + 1),
                    nickname = o.optString("nickname", "热心朋友").ifBlank { "热心朋友" },
                    totalAmountYuan = o.optDouble("total_amount_yuan", fen / 100.0),
                    totalAmountFen = fen,
                    level = lvl,
                    levelTitle = o.optString("level_title", levelTitle(lvl))
                )
            )
        }
        return list
    }

    /**
     * Fetches sponsor card config + Top-3 leaderboard from the self-hosted server.
     * Returns null immediately if no server URL is configured or if offline/unreachable.
     */
    fun fetchRemoteSponsorConfig(context: Context): RemoteSponsorCard? {
        val baseUrl = getServerBaseUrl(context)
        if (baseUrl.isEmpty()) return null
        return try {
            val conn = (URL("$baseUrl/api/sponsor/config").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2500
                readTimeout = 2500
            }
            if (conn.responseCode != 200) {
                conn.disconnect()
                return null
            }
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            conn.disconnect()
            val json = JSONObject(body)
            RemoteSponsorCard(
                enabled = json.optBoolean("enabled", false),
                monthlyCap = json.optInt("monthly_cap", SponsorConfig.DEFAULT_MONTHLY_CAP).coerceIn(1, 10),
                countdownSec = json.optInt("countdown_sec", SponsorConfig.DEFAULT_COUNTDOWN_SEC).coerceIn(3, 15),
                title = json.optString("title", "感谢使用通话录屏助手"),
                body = json.optString("body", defaultPreviewCard().body),
                actionText = json.optString("action_text", "点击卡片前往赞助支持"),
                actionUrl = json.optString("action_url", SponsorConfig.DEFAULT_AFDIAN_URL),
                afdianUrl = json.optString("afdian_url", SponsorConfig.DEFAULT_AFDIAN_URL),
                totalSupporters = json.optInt("total_supporters", 0).coerceAtLeast(0),
                topSponsors = parseLeaderboardArray(json.optJSONArray("top_sponsors"))
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun fetchLeaderboard(context: Context, limit: Int = 20): Result<LeaderboardResponse> {
        return runCatching {
            val baseUrl = getServerBaseUrl(context)
            require(baseUrl.isNotEmpty()) { "尚未配置个人服务器地址" }

            val conn = (URL("$baseUrl/api/sponsor/leaderboard?limit=$limit").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
            }
            val respCode = conn.responseCode
            val stream = if (respCode in 200..299) conn.inputStream else conn.errorStream
            val respText = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
            conn.disconnect()
            if (respCode !in 200..299) error("获取排行榜失败（HTTP $respCode）")

            val json = JSONObject(respText)
            LeaderboardResponse(
                totalSupporters = json.optInt("total_supporters", 0).coerceAtLeast(0),
                leaderboard = parseLeaderboardArray(json.optJSONArray("leaderboard"))
            )
        }
    }

    fun updateNickname(context: Context, rawNickname: String): Result<String> {
        return runCatching {
            val clean = rawNickname.trim().take(20)
            require(clean.isNotEmpty()) { "昵称不能为空" }
            saveLocalNickname(context, clean)

            val baseUrl = getServerBaseUrl(context)
            require(baseUrl.isNotEmpty()) { "已保存在本地，配置服务器地址后自动同步至排行榜" }

            val reqJson = JSONObject().apply {
                put("device_hash", getAnonymousDeviceHash(context))
                put("nickname", clean)
            }.toString()

            val conn = (URL("$baseUrl/api/sponsor/nickname").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5000
                readTimeout = 5000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(reqJson) }
            val respCode = conn.responseCode
            val stream = if (respCode in 200..299) conn.inputStream else conn.errorStream
            val respText = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
            conn.disconnect()
            if (respCode !in 200..299) {
                val detail = runCatching { JSONObject(respText).optString("detail") }.getOrNull()
                error(detail?.takeIf { it.isNotBlank() } ?: "修改昵称失败（HTTP $respCode）")
            }
            clean
        }
    }

    /**
     * Redeems either:
     *  - A license code (`CSR-XXXX-XXXX-XXXX`) via POST /api/license/activate
     *  - An Afdian order number (fallback when card-stock runs out or for custom Red Packets)
     *    via POST /api/sponsor/claim-by-order
     * Verifies the returned ECDSA P-256 token and stores it locally for offline verification.
     */
    fun activateCode(context: Context, rawCode: String, nickname: String? = null): Result<SupporterStatus> {
        return runCatching {
            val cleaned = rawCode.trim()
            require(cleaned.length >= 6) { "请输入有效的激活码（CSR-XXXX-XXXX-XXXX）或爱发电订单号" }

            val baseUrl = getServerBaseUrl(context)
            require(baseUrl.isNotEmpty()) { "尚未配置个人服务器地址（可在「我的 → 后端服务器地址」填入）" }

            val isCode = cleaned.uppercase(Locale.US).startsWith("CSR-")
            val endpoint = if (isCode) "$baseUrl/api/license/activate" else "$baseUrl/api/sponsor/claim-by-order"

            val deviceHash = getAnonymousDeviceHash(context)
            val chosenNick = nickname?.trim()?.take(20)?.takeIf { it.isNotEmpty() }
                ?: sp(context).getString(KEY_LOCAL_NICKNAME, null)?.takeIf { it.isNotBlank() }

            val reqJson = JSONObject().apply {
                if (isCode) {
                    put("code", cleaned.uppercase(Locale.US))
                } else {
                    put("order_no", cleaned)
                }
                put("device_hash", deviceHash)
                if (!chosenNick.isNullOrEmpty()) {
                    put("nickname", chosenNick)
                }
            }.toString()

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(reqJson) }
            val respCode = conn.responseCode
            val stream = if (respCode in 200..299) conn.inputStream else conn.errorStream
            val respText = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
            conn.disconnect()

            if (respCode !in 200..299) {
                val detail = runCatching { JSONObject(respText).optString("detail") }.getOrNull()
                error(detail?.takeIf { it.isNotBlank() } ?: "激活失败（HTTP $respCode）")
            }

            val respJson = JSONObject(respText)
            val token = respJson.optString("token", "")
            require(token.contains(".")) { "服务器返回的凭证格式异常" }

            val parsed = parseAndVerifyToken(context, token)
                ?: error("凭证签名校验失败（请确认客户端公钥与服务器私钥匹配）")

            sp(context).edit().putString(KEY_LICENSE_TOKEN, token).apply()
            if (parsed.nickname.isNotBlank()) {
                saveLocalNickname(context, parsed.nickname)
            }
            val addedFen = respJson.optLong("added_amount_fen", 0L)
            if (addedFen > 0L) {
                appendLocalHistoryRecord(
                    context,
                    SponsorHistoryRecord(
                        timestampSec = System.currentTimeMillis() / 1000L,
                        maskedCode = parsed.maskedCode,
                        tier = respJson.optString("tier", parsed.tier),
                        amountFen = addedFen,
                        cumulativeAfterFen = parsed.totalAmountFen,
                        source = if (isCode) "activation" else "order_claim"
                    )
                )
            }
            parsed
        }
    }

    fun getLocalHistory(context: Context): List<SponsorHistoryRecord> {
        val raw = sp(context).getString(KEY_LOCAL_HISTORY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<SponsorHistoryRecord>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    SponsorHistoryRecord(
                        timestampSec = o.optLong("timestamp_sec", 0L),
                        maskedCode = o.optString("masked_code", ""),
                        tier = o.optString("tier", ""),
                        amountFen = o.optLong("amount_fen", 0L),
                        cumulativeAfterFen = o.optLong("cumulative_after_fen", 0L),
                        source = o.optString("source", "local")
                    )
                )
            }
            list.sortedByDescending { it.timestampSec }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun appendLocalHistoryRecord(context: Context, rec: SponsorHistoryRecord) {
        val existing = getLocalHistory(context).toMutableList()
        if (rec.maskedCode.isNotEmpty() && existing.any { it.maskedCode == rec.maskedCode && it.amountFen == rec.amountFen }) {
            return
        }
        existing.add(0, rec)
        val arr = JSONArray()
        existing.take(100).forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("timestamp_sec", r.timestampSec)
                    put("masked_code", r.maskedCode)
                    put("tier", r.tier)
                    put("amount_fen", r.amountFen)
                    put("cumulative_after_fen", r.cumulativeAfterFen)
                    put("source", r.source)
                }
            )
        }
        sp(context).edit().putString(KEY_LOCAL_HISTORY, arr.toString()).apply()
    }

    /**
     * Fetches server-side sponsorship history for this device and merges with local offline cache.
     */
    fun fetchSponsorHistory(context: Context): List<SponsorHistoryRecord> {
        val local = getLocalHistory(context)
        val baseUrl = getServerBaseUrl(context)
        if (baseUrl.isEmpty()) return local
        return try {
            val dh = getAnonymousDeviceHash(context)
            val conn = (URL("$baseUrl/api/sponsor/history?device_hash=$dh").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return local
            }
            val respText = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            conn.disconnect()
            val arr = JSONObject(respText).optJSONArray("records") ?: return local
            val remote = mutableListOf<SponsorHistoryRecord>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                remote.add(
                    SponsorHistoryRecord(
                        timestampSec = o.optLong("timestamp_sec", 0L),
                        maskedCode = o.optString("masked_code", ""),
                        tier = o.optString("tier", ""),
                        amountFen = o.optLong("amount_fen", 0L),
                        cumulativeAfterFen = o.optLong("cumulative_after_fen", 0L),
                        source = o.optString("source", "server")
                    )
                )
            }
            if (remote.isNotEmpty()) remote else local
        } catch (_: Throwable) {
            local
        }
    }

    fun clearLocalLicense(context: Context) {
        sp(context).edit().remove(KEY_LICENSE_TOKEN).apply()
    }

    fun getSupporterStatus(context: Context): SupporterStatus {
        val token = sp(context).getString(KEY_LICENSE_TOKEN, null)
            ?: return SupporterStatus(isSupporter = false, nickname = getLocalNickname(context))
        return parseAndVerifyToken(context, token)
            ?: SupporterStatus(isSupporter = false, nickname = getLocalNickname(context))
    }

    private fun parseAndVerifyToken(context: Context, token: String): SupporterStatus? {
        return try {
            val parts = token.split(".")
            if (parts.size != 2) return null
            val payloadB64 = parts[0]
            val sigB64 = parts[1]

            // Verify ECDSA P-256 signature when PUBLIC_KEY_SPKI_B64 is embedded
            val pubKeyB64 = SponsorConfig.PUBLIC_KEY_SPKI_B64.trim()
            if (pubKeyB64.isNotEmpty()) {
                val pubBytes = Base64.decode(pubKeyB64, Base64.DEFAULT)
                val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pubBytes))
                val sigBytes = Base64.decode(sigB64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                val verifier = Signature.getInstance("SHA256withECDSA").apply {
                    initVerify(pubKey)
                    update(payloadB64.toByteArray(Charsets.US_ASCII))
                }
                if (!verifier.verify(sigBytes)) return null
            }

            val payloadJsonStr = String(
                Base64.decode(payloadB64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING),
                Charsets.UTF_8
            )
            val json = JSONObject(payloadJsonStr)
            val tokenDevice = json.optString("device", "")
            val localDevice = getAnonymousDeviceHash(context)
            if (tokenDevice.isNotEmpty() && !tokenDevice.equals(localDevice, ignoreCase = true)) {
                return null
            }

            val tier = json.optString("tier", "QUARTERLY")
            val totalFen = json.optLong(
                "totalAmountFen",
                when (tier) {
                    "LIFETIME" -> 1000L
                    "YEARLY" -> 300L
                    else -> 100L
                }
            )
            val celebLevel = json.optInt("celebrationLevel", computeCelebrationLevel(totalFen))
            val nick = json.optString("nickname", getLocalNickname(context)).ifBlank { "热心朋友" }

            val expiresAt = json.optLong("expiresAt", 0L)
            val nowSec = System.currentTimeMillis() / 1000L
            if (expiresAt > 0L && nowSec > expiresAt) {
                // Expired ad-free window, but still preserve cumulative amount record
                return SupporterStatus(
                    isSupporter = false,
                    totalAmountFen = totalFen,
                    celebrationLevel = celebLevel,
                    levelTitle = levelTitle(celebLevel),
                    nickname = nick
                )
            }

            val code = json.optString("code", "")
            val masked = if (code.length >= 8) "${code.take(4)}****${code.takeLast(4)}" else code
            val tierLabel = when (tier) {
                "LIFETIME" -> "永久免打扰赞助者"
                "YEARLY" -> "年度免打扰赞助者"
                else -> "季度免打扰赞助者"
            }
            SupporterStatus(
                isSupporter = true,
                tier = tier,
                tierLabel = tierLabel,
                expiresAtSec = expiresAt,
                maskedCode = masked,
                totalAmountFen = totalFen,
                celebrationLevel = celebLevel,
                levelTitle = levelTitle(celebLevel),
                nickname = nick
            )
        } catch (_: Throwable) {
            null
        }
    }
}
