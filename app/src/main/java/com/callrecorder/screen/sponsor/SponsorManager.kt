package com.callrecorder.screen.sponsor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.callrecorder.screen.BuildConfig
import com.callrecorder.screen.i18n.tr
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

data class LeaderboardEntry(
    val rank: Int,
    val nickname: String,
    val totalAmountYuan: Double,
    val totalAmountFen: Long,
    val level: Int,
    val levelTitle: String,
    val avatarUrl: String = ""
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

data class BoundDevice(
    val deviceHash: String,
    val maskedDeviceId: String,
    val deviceName: String,
    val slotType: String, // "NONE" | "TIMED" | "LIFETIME"
    val isCurrent: Boolean,
    val lastSeenAt: Long
)

data class UserAccountState(
    val userId: Long,
    val username: String,
    val email: String,
    val emailVerified: Boolean = false,
    val needEmailVerifyPrompt: Boolean = false,
    val appealEmail: String = "",
    val smtpConfigured: Boolean = false,
    val nickname: String,
    val avatarUrl: String = "",
    val totalAmountFen: Long,
    val celebrationLevel: Int,
    val levelTitle: String,
    val lifetimeSlotsTotal: Int,
    val lifetimeSlotsUsed: Int,
    val lifetimeSlotsAvailable: Int,
    val tempExpiresAtSec: Long,
    val timedSlotAvailable: Boolean,
    val forceReleaseCooldownSec: Long,
    val currentDeviceSlot: String, // "NONE" | "TIMED" | "LIFETIME"
    val devices: List<BoundDevice>,
    val bonusGranted: Boolean = false,
    val bonusDays: Int = 0
)

data class PublicServerConfig(
    val appealEmail: String = "",
    val smtpConfigured: Boolean = false
)

data class RecoveryResetResult(
    val username: String,
    val usernames: List<String>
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

data class SavedAccount(
    val username: String,
    val password: String,
    val nickname: String = "",
    val lastUsedAt: Long = 0L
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
    val nickname: String = "热心朋友",
    val lifetimeSlotsTotal: Int = 0
)

/**
 * Manages v2.0 User-ID Multi-Device Account + Offline ECDSA P-256 License Verification:
 * - Register (username + password + optional recovery email -> 30-day ad-free trial bonus!)
 * - Login & Bearer Session sync (`GET /api/auth/me`)
 * - Two-Phase Online Device Slot Migration (release on source phone -> claim on target phone)
 * - Every ¥10 cumulative unlocks +1 permanent ad-free device slot (¥10=1, ¥20=2, ¥30=3...)
 * - Dual-mode code (`CSR-...`) & Afdian order-number redemption
 */
object SponsorManager {

    const val LIFETIME_THRESHOLD_FEN = 1000L
    const val GRACE_LAUNCH_COUNT = 5

    private const val PREF_NAME = "call_recorder_sponsor_prefs"
    private const val KEY_SERVER_URL = "custom_server_url"
    private const val KEY_SESSION_TOKEN = "user_session_token"
    private const val KEY_ACCOUNT_JSON = "cached_account_json"
    private const val KEY_LICENSE_TOKEN = "license_token"
    private const val KEY_LOCAL_NICKNAME = "local_nickname"
    private const val KEY_LOCAL_HISTORY = "local_sponsor_history_json"
    private const val KEY_VIEW_MONTH = "sponsor_view_month"
    private const val KEY_VIEW_COUNT = "sponsor_view_count"
    private const val KEY_TOTAL_LAUNCH_COUNT = "total_launch_count"
    private const val KEY_SAVED_ACCOUNTS_ENC = "saved_accounts_enc_v1"
    private const val KEY_REMEMBER_DEFAULT = "remember_password_default"
    private const val KEYSTORE_ALIAS = "csr_saved_accounts_aes_v1"

    val MILESTONE_BADGES: List<MilestoneBadge> = listOf(
        MilestoneBadge(0, 100L, "🍬", "甜蜜初遇", "甜蜜糖果派对"),
        MilestoneBadge(1, 1000L, "☕", "永恒咖啡", "黄金咖啡时光"),
        MilestoneBadge(2, 2000L, "🎇", "璀璨星光", "极光霓虹烟花"),
        MilestoneBadge(3, 4000L, "☄️", "炽焰流星", "雷电流星风暴"),
        MilestoneBadge(4, 8000L, "👑", "皇冠超新星", "皇冠银河超新星"),
        MilestoneBadge(5, 16000L, "🌌", "宇宙传奇", "曲速星门传奇")
    )

    private fun sp(context: Context) = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getCustomServerBaseUrl(context: Context): String {
        // Release builds NEVER accept custom server overrides to prevent forged-server spoofing.
        if (!BuildConfig.DEBUG) return ""
        return (sp(context).getString(KEY_SERVER_URL, null) ?: "").trim().trimEnd('/')
    }

    fun getServerBaseUrl(context: Context): String {
        val custom = getCustomServerBaseUrl(context)
        if (custom.isNotEmpty()) return custom
        return EndpointResolver.getCachedActiveUrl(context)
            ?: SponsorConfig.BUILTIN_ENDPOINTS.firstOrNull()?.trimEnd('/')
            ?: ""
    }

    fun getEffectiveAfdianUrl(context: Context): String {
        return EndpointResolver.getCachedRemoteAfdianUrl(context)
            ?: SponsorConfig.DEFAULT_AFDIAN_URL
    }

    fun setCustomServerBaseUrl(context: Context, url: String?) {
        if (!BuildConfig.DEBUG) return
        sp(context).edit().putString(KEY_SERVER_URL, url?.trim()?.trimEnd('/') ?: "").apply()
        EndpointResolver.invalidateCache(context)
    }

    /**
     * Increments cold-launch count and returns true while the user is within the initial
     * grace period (first [GRACE_LAUNCH_COUNT] launches -> zero sponsor splash interruption).
     */
    fun recordAndCheckGraceLaunch(context: Context): Boolean {
        val prefs = sp(context)
        val next = prefs.getInt(KEY_TOTAL_LAUNCH_COUNT, 0) + 1
        prefs.edit().putInt(KEY_TOTAL_LAUNCH_COUNT, next).apply()
        return next <= GRACE_LAUNCH_COUNT
    }

    fun getTotalLaunchCount(context: Context): Int = sp(context).getInt(KEY_TOTAL_LAUNCH_COUNT, 0)

    // -----------------------------------------------------------------------
    // Encrypted Saved Accounts Store (Remember Password + Quick Account Switcher)
    // -----------------------------------------------------------------------
    fun getRememberPasswordDefault(context: Context): Boolean =
        sp(context).getBoolean(KEY_REMEMBER_DEFAULT, true)

    fun setRememberPasswordDefault(context: Context, remember: Boolean) {
        sp(context).edit().putBoolean(KEY_REMEMBER_DEFAULT, remember).apply()
    }

    private fun getOrCreateLocalCredKey(context: Context): SecretKey {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) return existing
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            kg.init(
                KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            kg.generateKey()
        } catch (_: Throwable) {
            // Safe device-bound fallback if AndroidKeyStore is unavailable on an exotic ROM
            val raw = MessageDigest.getInstance("SHA-256")
                .digest("csr-local-cred:${getAnonymousDeviceHash(context)}".toByteArray(Charsets.UTF_8))
            SecretKeySpec(raw, "AES")
        }
    }

    private fun encryptSavedAccountsJson(context: Context, jsonStr: String): String? {
        return try {
            val key = getOrCreateLocalCredKey(context)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key)
            }
            val iv = cipher.iv
            val ct = cipher.doFinal(jsonStr.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + ct.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(ct, 0, combined, 1 + iv.size, ct.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        }
    }

    private fun decryptSavedAccountsJson(context: Context, blob: String): String? {
        return try {
            val combined = Base64.decode(blob, Base64.DEFAULT)
            if (combined.size < 14) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen < 8 || combined.size <= 1 + ivLen) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ct = combined.copyOfRange(1 + ivLen, combined.size)
            val key = getOrCreateLocalCredKey(context)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            }
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    fun getSavedAccounts(context: Context): List<SavedAccount> {
        val enc = sp(context).getString(KEY_SAVED_ACCOUNTS_ENC, null) ?: return emptyList()
        val raw = decryptSavedAccountsJson(context, enc) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = mutableListOf<SavedAccount>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("username", "").trim()
                val p = o.optString("password", "")
                if (u.isNotEmpty() && p.isNotEmpty()) {
                    out.add(
                        SavedAccount(
                            username = u,
                            password = p,
                            nickname = o.optString("nickname", ""),
                            lastUsedAt = o.optLong("last_used_at", 0L)
                        )
                    )
                }
            }
            out.sortedByDescending { it.lastUsedAt }
        }.getOrDefault(emptyList())
    }

    fun saveAccountCredential(context: Context, username: String, password: String, nickname: String = "") {
        val cleanUser = username.trim()
        if (cleanUser.isEmpty() || password.isEmpty()) return
        val existing = getSavedAccounts(context).filterNot { it.username.equals(cleanUser, ignoreCase = true) }
        val updated = listOf(
            SavedAccount(
                username = cleanUser,
                password = password,
                nickname = nickname.trim(),
                lastUsedAt = System.currentTimeMillis()
            )
        ) + existing.take(9)
        writeSavedAccounts(context, updated)
    }

    fun removeSavedAccount(context: Context, username: String) {
        val remaining = getSavedAccounts(context).filterNot { it.username.equals(username.trim(), ignoreCase = true) }
        writeSavedAccounts(context, remaining)
    }

    private fun writeSavedAccounts(context: Context, list: List<SavedAccount>) {
        val arr = JSONArray()
        list.forEach { a ->
            arr.put(
                JSONObject().apply {
                    put("username", a.username)
                    put("password", a.password)
                    put("nickname", a.nickname)
                    put("last_used_at", a.lastUsedAt)
                }
            )
        }
        val enc = encryptSavedAccountsJson(context, arr.toString()) ?: return
        sp(context).edit().putString(KEY_SAVED_ACCOUNTS_ENC, enc).apply()
    }

    fun getSessionToken(context: Context): String? =
        sp(context).getString(KEY_SESSION_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun isLoggedIn(context: Context): Boolean = getSessionToken(context) != null

    fun logout(context: Context) {
        val oldToken = getSessionToken(context)
        sp(context).edit()
            .remove(KEY_SESSION_TOKEN)
            .remove(KEY_ACCOUNT_JSON)
            .remove(KEY_LICENSE_TOKEN)
            .apply()
        if (!oldToken.isNullOrBlank()) {
            val appCtx = context.applicationContext
            Thread({
                runCatching {
                    val base = EndpointResolver.resolveActiveEndpoint(appCtx)
                    if (base.isNotEmpty()) {
                        val conn = (URL("$base/api/auth/logout").openConnection() as HttpURLConnection).apply {
                            requestMethod = "POST"
                            connectTimeout = 4000
                            readTimeout = 4000
                            setRequestProperty("Authorization", "Bearer $oldToken")
                        }
                        runCatching { conn.responseCode }
                        conn.disconnect()
                    }
                }
            }, "LogoutRevokeThread").start()
        }
    }

    fun getCachedAccount(context: Context): UserAccountState? {
        val raw = sp(context).getString(KEY_ACCOUNT_JSON, null) ?: return null
        return runCatching { parseAccountState(context, JSONObject(raw)) }.getOrNull()
    }

    fun getDeviceDisplayName(): String = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(44)

    private fun localizeDefaultNickname(context: Context, raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.isEmpty() || trimmed == "热心朋友") {
            context.tr("热心朋友", "Kind Friend", "熱心朋友")
        } else {
            trimmed
        }
    }

    fun getLocalNickname(context: Context): String {
        getCachedAccount(context)?.nickname?.takeIf { it.isNotBlank() }?.let { return it }
        val saved = sp(context).getString(KEY_LOCAL_NICKNAME, null) ?: ""
        return localizeDefaultNickname(context, saved)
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

    fun levelTitle(context: Context, level: Int): String = when {
        level <= 0 -> context.tr("暖心支持者", "Supporter", "暖心支持者")
        level == 1 -> context.tr("永久咖啡大佬", "Coffee Patron", "永久咖啡大佬")
        level == 2 -> context.tr("璀璨星光大佬", "Starlight Patron", "璀璨星光大佬")
        level == 3 -> context.tr("炽焰传说大佬", "Meteor Legend", "熾焰傳說大佬")
        level == 4 -> context.tr("皇冠荣耀大佬", "Crown Nova", "皇冠榮耀大佬")
        else -> context.tr("宇宙传奇大佬", "Cosmic Legend", "宇宙傳奇大佬")
    }

    fun nextMilestoneFen(totalAmountFen: Long): Long {
        if (totalAmountFen < LIFETIME_THRESHOLD_FEN) return LIFETIME_THRESHOLD_FEN
        val currentLevel = computeCelebrationLevel(totalAmountFen)
        return (LIFETIME_THRESHOLD_FEN * 2.0.pow(currentLevel.toDouble())).toLong()
    }

    fun formatYuan(fen: Long): String {
        return if (fen % 100L == 0L) "¥${fen / 100L}" else "¥${"%.2f".format(Locale.US, fen / 100.0)}"
    }

    fun getCurrentYearMonth(): String = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())

    fun getMonthlyViewCount(context: Context): Int {
        val prefs = sp(context)
        if (prefs.getString(KEY_VIEW_MONTH, "") != getCurrentYearMonth()) return 0
        return prefs.getInt(KEY_VIEW_COUNT, 0).coerceAtLeast(0)
    }

    fun recordSponsorView(context: Context): Int {
        val curMonth = getCurrentYearMonth()
        val nextCount = getMonthlyViewCount(context) + 1
        sp(context).edit().putString(KEY_VIEW_MONTH, curMonth).putInt(KEY_VIEW_COUNT, nextCount).apply()
        return nextCount
    }

    fun defaultPreviewCard(): RemoteSponsorCard {
        return RemoteSponsorCard(
            enabled = true,
            monthlyCap = SponsorConfig.DEFAULT_MONTHLY_CAP,
            countdownSec = SponsorConfig.DEFAULT_COUNTDOWN_SEC,
            title = "感谢使用通话录屏助手",
            body = "本软件核心功能全部免费且开源，绝不接入任何第三方流氓广告 SDK。\n\n" +
                "注册账号即送 30 天免打扰；每个自然月最多展示 4 次赞助提示页，累计赞助每满 ¥10 自动解锁 1 台手机永久免打扰！",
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

    fun defaultPreviewCard(context: Context): RemoteSponsorCard {
        return RemoteSponsorCard(
            enabled = true,
            monthlyCap = SponsorConfig.DEFAULT_MONTHLY_CAP,
            countdownSec = SponsorConfig.DEFAULT_COUNTDOWN_SEC,
            title = context.tr(
                "感谢使用通话录屏助手",
                "Thanks for using CallScreenRecorder",
                "感謝使用通話錄屏助手"
            ),
            body = context.tr(
                "本软件核心功能全部免费且开源，绝不接入任何第三方流氓广告 SDK。\n\n" +
                    "注册账号即送 30 天免打扰；每个自然月最多展示 4 次赞助提示页，累计赞助每满 ¥10 自动解锁 1 台手机永久免打扰！",
                "Free & open-source with zero third-party ad SDKs.\n\n" +
                    "Register for a free 30-day ad-free trial. Sponsor prompts appear at most 4 times per month, and every ¥10 cumulative unlocks 1 lifetime ad-free device slot!",
                "本軟體核心功能完全免費開源，絕不接入任何第三方廣告 SDK。\n\n" +
                    "註冊帳號即送 30 天免打擾；每月最多顯示 4 次贊助提示，累計贊助每滿 ¥10 自動解鎖 1 台裝置永久免打擾！"
            ),
            actionText = context.tr(
                "点击卡片前往赞助支持（¥1 起）",
                "Tap to support (from ¥1)",
                "點擊卡片前往贊助支持（¥1 起）"
            ),
            actionUrl = SponsorConfig.DEFAULT_AFDIAN_URL,
            afdianUrl = SponsorConfig.DEFAULT_AFDIAN_URL,
            totalSupporters = 3,
            topSponsors = listOf(
                LeaderboardEntry(
                    1,
                    context.tr("（预览示例）咖啡大佬", "(Sample) Coffee Patron", "（預覽範例）咖啡大佬"),
                    40.0,
                    4000L,
                    3,
                    levelTitle(context, 3)
                ),
                LeaderboardEntry(
                    2,
                    context.tr("（预览示例）星光支持者", "(Sample) Starlight Supporter", "（預覽範例）星光支持者"),
                    20.0,
                    2000L,
                    2,
                    levelTitle(context, 2)
                ),
                LeaderboardEntry(
                    3,
                    context.tr("（预览示例）热心朋友", "(Sample) Kind Friend", "（預覽範例）熱心朋友"),
                    10.0,
                    1000L,
                    1,
                    levelTitle(context, 1)
                )
            )
        )
    }

    // -----------------------------------------------------------------------
    // HTTP Helpers (with automatic multi-tier failover via EndpointResolver)
    // -----------------------------------------------------------------------
    private fun postJson(context: Context, path: String, body: JSONObject, requireAuth: Boolean = false): JSONObject {
        val token = getSessionToken(context)
        if (requireAuth) {
            require(!token.isNullOrEmpty()) {
                context.tr("请先登录或注册账号后再操作", "Please sign in or register first", "請先登入或註冊帳號後再操作")
            }
        }
        val manual = getCustomServerBaseUrl(context)
        val firstUrl = EndpointResolver.resolveActiveEndpoint(context, forceRefresh = false)
        require(firstUrl.isNotEmpty()) {
            context.tr(
                "暂时无法连接服务器，请检查网络或稍后再试",
                "Server unreachable. Check your network and try again",
                "暫時無法連線伺服器，請檢查網路或稍後再試"
            )
        }

        return try {
            executePostJson(context, firstUrl, path, body, token, requireAuth)
        } catch (e: java.io.IOException) {
            if (manual.isNotEmpty()) throw e
            EndpointResolver.invalidateCache(context)
            val fallbackUrl = EndpointResolver.resolveActiveEndpoint(context, forceRefresh = true)
            if (fallbackUrl.isEmpty() || fallbackUrl == firstUrl) throw e
            executePostJson(context, fallbackUrl, path, body, token, requireAuth)
        }
    }

    private fun executePostJson(
        context: Context,
        baseUrl: String,
        path: String,
        body: JSONObject,
        token: String?,
        requireAuth: Boolean
    ): JSONObject {
        val conn = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 8000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (!token.isNullOrEmpty()) setRequestProperty("Authorization", "Bearer $token")
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val respText = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
        conn.disconnect()
        if (code !in 200..299) {
            if (code == 401 && requireAuth) {
                sp(context).edit().remove(KEY_SESSION_TOKEN).apply()
            }
            val detail = runCatching { JSONObject(respText).optString("detail") }.getOrNull()
            error(detail?.takeIf { it.isNotBlank() } ?: context.tr("请求失败（HTTP $code）", "Request failed (HTTP $code)", "請求失敗（HTTP $code）"))
        }
        return JSONObject(respText)
    }

    private fun getJson(context: Context, pathAndQuery: String, requireAuth: Boolean = false, timeoutMs: Int = 5000): JSONObject {
        val token = getSessionToken(context)
        if (requireAuth) {
            require(!token.isNullOrEmpty()) { context.tr("请先登录账号", "Please sign in first", "請先登入帳號") }
        }
        val manual = getCustomServerBaseUrl(context)
        val firstUrl = EndpointResolver.resolveActiveEndpoint(context, forceRefresh = false)
        require(firstUrl.isNotEmpty()) {
            context.tr("暂时无法连接服务器，请检查网络", "Server unreachable. Check your network", "暫時無法連線伺服器，請檢查網路")
        }

        return try {
            executeGetJson(context, firstUrl, pathAndQuery, token, requireAuth, timeoutMs)
        } catch (e: java.io.IOException) {
            if (manual.isNotEmpty()) throw e
            EndpointResolver.invalidateCache(context)
            val fallbackUrl = EndpointResolver.resolveActiveEndpoint(context, forceRefresh = true)
            if (fallbackUrl.isEmpty() || fallbackUrl == firstUrl) throw e
            executeGetJson(context, fallbackUrl, pathAndQuery, token, requireAuth, timeoutMs)
        }
    }

    private fun executeGetJson(
        context: Context,
        baseUrl: String,
        pathAndQuery: String,
        token: String?,
        requireAuth: Boolean,
        timeoutMs: Int
    ): JSONObject {
        val conn = (URL("$baseUrl$pathAndQuery").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            if (!token.isNullOrEmpty()) setRequestProperty("Authorization", "Bearer $token")
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val respText = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
        conn.disconnect()
        if (code !in 200..299) {
            if (code == 401 && requireAuth) {
                sp(context).edit().remove(KEY_SESSION_TOKEN).apply()
            }
            val detail = runCatching { JSONObject(respText).optString("detail") }.getOrNull()
            error(detail?.takeIf { it.isNotBlank() } ?: context.tr("请求失败（HTTP $code）", "Request failed (HTTP $code)", "請求失敗（HTTP $code）"))
        }
        return JSONObject(respText)
    }

    private fun parseAccountState(context: Context, json: JSONObject): UserAccountState {
        val devArr = json.optJSONArray("devices")
        val devs = mutableListOf<BoundDevice>()
        if (devArr != null) {
            for (i in 0 until devArr.length()) {
                val d = devArr.optJSONObject(i) ?: continue
                devs.add(
                    BoundDevice(
                        deviceHash = d.optString("device_hash", ""),
                        maskedDeviceId = d.optString("masked_device_id", ""),
                        deviceName = d.optString("device_name", context.tr("Android 设备", "Android Device", "Android 裝置")),
                        slotType = d.optString("slot_type", "NONE"),
                        isCurrent = d.optBoolean("is_current", false),
                        lastSeenAt = d.optLong("last_seen_at", 0L)
                    )
                )
            }
        }
        val totalFen = json.optLong("total_amount_fen", 0L)
        val lvl = json.optInt("celebration_level", computeCelebrationLevel(totalFen))
        return UserAccountState(
            userId = json.optLong("user_id", 0L),
            username = json.optString("username", ""),
            email = json.optString("email", ""),
            emailVerified = json.optBoolean("email_verified", false),
            needEmailVerifyPrompt = json.optBoolean("need_email_verify_prompt", false),
            appealEmail = json.optString("appeal_email", ""),
            smtpConfigured = json.optBoolean("smtp_configured", false),
            nickname = localizeDefaultNickname(context, json.optString("nickname", "")),
            avatarUrl = json.optString("avatar_url", ""),
            totalAmountFen = totalFen,
            celebrationLevel = lvl,
            levelTitle = levelTitle(context, lvl),
            lifetimeSlotsTotal = json.optInt("lifetime_slots_total", (totalFen / LIFETIME_THRESHOLD_FEN).toInt()),
            lifetimeSlotsUsed = json.optInt("lifetime_slots_used", 0),
            lifetimeSlotsAvailable = json.optInt("lifetime_slots_available", 0),
            tempExpiresAtSec = json.optLong("temp_expires_at", 0L),
            timedSlotAvailable = json.optBoolean("timed_slot_available", false),
            forceReleaseCooldownSec = json.optLong("force_release_cooldown_sec", 0L),
            currentDeviceSlot = json.optString("current_device_slot", "NONE"),
            devices = devs,
            bonusGranted = json.optBoolean("bonus_granted", false),
            bonusDays = json.optInt("bonus_days", 0)
        )
    }

    private fun persistAccountAndLicense(context: Context, respJson: JSONObject): UserAccountState {
        val state = parseAccountState(context, respJson)
        val editor = sp(context).edit()
        respJson.optString("session_token", "").takeIf { it.isNotBlank() }?.let {
            editor.putString(KEY_SESSION_TOKEN, it)
        }
        editor.putString(KEY_ACCOUNT_JSON, respJson.toString())
        editor.putString(KEY_LOCAL_NICKNAME, state.nickname)

        val licToken = if (respJson.isNull("license_token")) "" else respJson.optString("license_token", "")
        if (licToken.contains(".")) {
            val verified = parseAndVerifyToken(context, licToken)
            if (verified != null) {
                editor.putString(KEY_LICENSE_TOKEN, licToken)
            }
        } else {
            // Device does not hold an active slot on server -> immediately clear local offline token!
            editor.remove(KEY_LICENSE_TOKEN)
        }
        editor.apply()
        return state
    }

    // -----------------------------------------------------------------------
    // User-ID Account & 2-Phase Device Slot Migration APIs
    // -----------------------------------------------------------------------
    fun register(
        context: Context,
        username: String,
        password: String,
        email: String? = null,
        nickname: String? = null
    ): Result<UserAccountState> = runCatching {
        val req = JSONObject().apply {
            put("username", username.trim())
            put("password", password)
            if (!email.isNullOrBlank()) put("email", email.trim())
            if (!nickname.isNullOrBlank()) put("nickname", nickname.trim())
            put("device_hash", getAnonymousDeviceHash(context))
            put("device_name", getDeviceDisplayName())
        }
        val resp = postJson(context, "/api/auth/register", req, requireAuth = false)
        persistAccountAndLicense(context, resp)
    }

    fun login(context: Context, username: String, password: String): Result<UserAccountState> = runCatching {
        val req = JSONObject().apply {
            put("username", username.trim())
            put("password", password)
            put("device_hash", getAnonymousDeviceHash(context))
            put("device_name", getDeviceDisplayName())
        }
        val resp = postJson(context, "/api/auth/login", req, requireAuth = false)
        persistAccountAndLicense(context, resp)
    }

    fun fetchMeAndSync(context: Context): Result<UserAccountState> = runCatching {
        val dh = getAnonymousDeviceHash(context)
        val dname = java.net.URLEncoder.encode(getDeviceDisplayName(), "UTF-8")
        val resp = getJson(context, "/api/auth/me?device_hash=$dh&device_name=$dname", requireAuth = true)
        persistAccountAndLicense(context, resp)
    }

    fun releaseCurrentDeviceSlot(context: Context): Result<UserAccountState> = runCatching {
        val req = JSONObject().apply {
            put("device_hash", getAnonymousDeviceHash(context))
        }
        val resp = postJson(context, "/api/devices/release-slot", req, requireAuth = true)
        clearLocalLicense(context)
        persistAccountAndLicense(context, resp)
    }

    fun claimSlotForCurrentDevice(context: Context, preferredSlot: String? = null): Result<UserAccountState> = runCatching {
        val req = JSONObject().apply {
            put("device_hash", getAnonymousDeviceHash(context))
            put("device_name", getDeviceDisplayName())
            if (!preferredSlot.isNullOrBlank()) put("preferred_slot", preferredSlot)
        }
        val resp = postJson(context, "/api/devices/claim-slot", req, requireAuth = true)
        persistAccountAndLicense(context, resp)
    }

    fun forceReleaseDeviceSlot(context: Context, targetDeviceHash: String): Result<UserAccountState> = runCatching {
        val req = JSONObject().apply {
            put("target_device_hash", targetDeviceHash)
        }
        val resp = postJson(context, "/api/devices/force-release", req, requireAuth = true)
        persistAccountAndLicense(context, resp)
    }

    fun updateEmail(context: Context, email: String): Result<String> = runCatching {
        val req = JSONObject().apply { put("email", email.trim()) }
        val resp = postJson(context, "/api/auth/email", req, requireAuth = true)
        val saved = resp.optString("email", email.trim())
        fetchMeAndSync(context)
        saved
    }

    fun uploadAvatar(context: Context, imageBytes: ByteArray): Result<UserAccountState> = runCatching {
        val b64 = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
        val req = JSONObject().apply {
            put("avatar_b64", b64)
            put("device_hash", getAnonymousDeviceHash(context))
        }
        val resp = postJson(context, "/api/sponsor/avatar", req, requireAuth = true)
        persistAccountAndLicense(context, resp)
    }

    fun resetAvatar(context: Context): Result<UserAccountState> = runCatching {
        val token = getSessionToken(context)
        require(!token.isNullOrEmpty()) { context.tr("请先登录账号", "Please sign in first", "請先登入帳號") }
        val baseUrl = EndpointResolver.resolveActiveEndpoint(context, forceRefresh = false)
        require(baseUrl.isNotEmpty()) {
            context.tr("暂时无法连接服务器，请检查网络", "Server unreachable. Check your network", "暫時無法連線伺服器，請檢查網路")
        }
        val dh = getAnonymousDeviceHash(context)
        val conn = (URL("$baseUrl/api/sponsor/avatar?device_hash=$dh").openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = 6000
            readTimeout = 6000
            setRequestProperty("Authorization", "Bearer $token")
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val respText = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } } ?: ""
        conn.disconnect()
        if (code !in 200..299) {
            val detail = runCatching { JSONObject(respText).optString("detail") }.getOrNull()
            error(detail?.takeIf { it.isNotBlank() } ?: context.tr("重置头像失败（HTTP $code）", "Failed to reset avatar (HTTP $code)", "重設頭像失敗（HTTP $code）"))
        }
        persistAccountAndLicense(context, JSONObject(respText))
    }

    private val weakPasswords = setOf(
        "12345678", "123456789", "1234567890",
        "password", "password1", "password123",
        "qwerty123", "abc12345", "abc123456",
        "a1234567", "a12345678", "admin123", "admin1234",
        "00000000", "11111111"
    )

    /** Returns a friendly error message if invalid, or null if password is strong enough. */
    fun validatePasswordStrength(password: String): String? {
        if (password.length < 8 || password.length > 64) return "密码长度需为 8 ~ 64 位"
        if (password.any { it.isWhitespace() }) return "密码不能包含空格"
        val hasLetter = password.any { it in 'a'..'z' || it in 'A'..'Z' }
        val hasDigit = password.any { it in '0'..'9' }
        if (!hasLetter || !hasDigit) return "密码需同时包含至少 1 个字母和 1 个数字"
        if (password.lowercase(Locale.US) in weakPasswords) return "该密码过于常见，请换一个更安全的组合"
        return null
    }

    fun validatePasswordStrength(context: Context, password: String): String? {
        if (password.length < 8 || password.length > 64) {
            return context.tr("密码长度需为 8 ~ 64 位", "Password must be 8–64 characters", "密碼長度需為 8 ~ 64 位")
        }
        if (password.any { it.isWhitespace() }) {
            return context.tr("密码不能包含空格", "Password cannot contain spaces", "密碼不能包含空格")
        }
        val hasLetter = password.any { it in 'a'..'z' || it in 'A'..'Z' }
        val hasDigit = password.any { it in '0'..'9' }
        if (!hasLetter || !hasDigit) {
            return context.tr(
                "密码需同时包含至少 1 个字母和 1 个数字",
                "Password must include at least 1 letter and 1 number",
                "密碼需同時包含至少 1 個字母和 1 個數字"
            )
        }
        if (password.lowercase(Locale.US) in weakPasswords) {
            return context.tr(
                "该密码过于常见，请换一个更安全的组合",
                "Password is too common. Choose a stronger one",
                "此密碼過於常見，請換一個更安全的組合"
            )
        }
        return null
    }

    fun fetchPublicConfig(context: Context): PublicServerConfig {
        return try {
            val resp = getJson(context, "/api/public/config", requireAuth = false, timeoutMs = 4000)
            PublicServerConfig(
                appealEmail = resp.optString("appeal_email", ""),
                smtpConfigured = resp.optBoolean("smtp_configured", false)
            )
        } catch (_: Throwable) {
            val cached = getCachedAccount(context)
            PublicServerConfig(
                appealEmail = cached?.appealEmail ?: "",
                smtpConfigured = cached?.smtpConfigured ?: false
            )
        }
    }

    fun sendRecoveryCode(context: Context, email: String): Result<String> = runCatching {
        val resp = postJson(
            context,
            "/api/auth/recovery/send-code",
            JSONObject().apply { put("email", email.trim()) },
            requireAuth = false
        )
        resp.optString(
            "message",
            context.tr("找回邮件已发送，请查收邮箱", "Recovery email sent. Check your inbox", "找回信件已寄出，請查收信箱")
        )
    }

    fun resetPasswordByEmail(
        context: Context,
        email: String,
        code: String,
        newPassword: String,
        username: String? = null
    ): Result<RecoveryResetResult> = runCatching {
        val req = JSONObject().apply {
            put("email", email.trim())
            put("code", code.trim())
            put("new_password", newPassword)
            if (!username.isNullOrBlank()) put("username", username.trim())
        }
        val resp = postJson(context, "/api/auth/recovery/reset-password", req, requireAuth = false)
        val arr = resp.optJSONArray("usernames")
        val list = mutableListOf<String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { list.add(it) }
            }
        }
        RecoveryResetResult(
            username = resp.optString("username", ""),
            usernames = list
        )
    }

    fun sendEmailVerifyCode(
        context: Context,
        purpose: String,
        email: String? = null,
        changeTicket: String? = null
    ): Result<String> = runCatching {
        val req = JSONObject().apply {
            put("purpose", purpose)
            if (!email.isNullOrBlank()) put("email", email.trim())
            if (!changeTicket.isNullOrBlank()) put("change_ticket", changeTicket.trim())
        }
        val resp = postJson(context, "/api/auth/email/send-code", req, requireAuth = true)
        resp.optString("masked_email", "")
    }

    fun verifyOldEmailCode(context: Context, code: String): Result<String> = runCatching {
        val req = JSONObject().apply { put("code", code.trim()) }
        val resp = postJson(context, "/api/auth/email/verify-old", req, requireAuth = true)
        resp.optString("change_ticket", "").also {
            require(it.isNotBlank()) {
                context.tr("原邮箱校验凭证生成失败", "Failed to verify current email", "原信箱驗證憑證產生失敗")
            }
        }
    }

    fun confirmEmailBinding(
        context: Context,
        email: String,
        code: String,
        changeTicket: String? = null
    ): Result<UserAccountState> = runCatching {
        val req = JSONObject().apply {
            put("email", email.trim())
            put("code", code.trim())
            put("device_hash", getAnonymousDeviceHash(context))
            if (!changeTicket.isNullOrBlank()) put("change_ticket", changeTicket.trim())
        }
        val resp = postJson(context, "/api/auth/email/confirm", req, requireAuth = true)
        persistAccountAndLicense(context, resp)
    }

    fun fetchSponsorMessages(context: Context, limit: Int = 30): List<SponsorMessageItem> {
        if (getServerBaseUrl(context).isEmpty()) return emptyList()
        return try {
            val resp = getJson(context, "/api/sponsor/messages?limit=$limit", requireAuth = false, timeoutMs = 4000)
            val arr = resp.optJSONArray("messages") ?: return emptyList()
            val out = mutableListOf<SponsorMessageItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val content = o.optString("content", "").trim()
                if (content.isNotEmpty()) {
                    out.add(
                        SponsorMessageItem(
                            id = o.optLong("id", i.toLong()),
                            amountYuan = o.optDouble("amount_yuan", 1.0),
                            senderLabel = o.optString("sender_label", "").let { raw ->
                                if (raw.isBlank() || raw == "热心赞助者") {
                                    context.tr("热心赞助者", "Supporter", "熱心贊助者")
                                } else {
                                    raw
                                }
                            },
                            content = content,
                            createdAt = o.optLong("created_at", 0L)
                        )
                    )
                }
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    // -----------------------------------------------------------------------
    // Sponsor Config, Leaderboard, Redemption, Nickname & History
    // -----------------------------------------------------------------------
    private fun parseLeaderboardArray(context: Context, arr: JSONArray?): List<LeaderboardEntry> {
        if (arr == null) return emptyList()
        val list = mutableListOf<LeaderboardEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val fen = o.optLong("total_amount_fen", 0L)
            val lvl = o.optInt("level", computeCelebrationLevel(fen))
            list.add(
                LeaderboardEntry(
                    rank = o.optInt("rank", i + 1),
                    nickname = localizeDefaultNickname(context, o.optString("nickname", "")),
                    totalAmountYuan = o.optDouble("total_amount_yuan", fen / 100.0),
                    totalAmountFen = fen,
                    level = lvl,
                    levelTitle = levelTitle(context, lvl),
                    avatarUrl = o.optString("avatar_url", "")
                )
            )
        }
        return list
    }

    fun fetchRemoteSponsorConfig(context: Context): RemoteSponsorCard? {
        if (getServerBaseUrl(context).isEmpty()) return null
        return try {
            val json = getJson(context, "/api/sponsor/config", requireAuth = false, timeoutMs = 2500)
            val fallbackCard = defaultPreviewCard(context)
            RemoteSponsorCard(
                enabled = json.optBoolean("enabled", false),
                monthlyCap = json.optInt("monthly_cap", SponsorConfig.DEFAULT_MONTHLY_CAP).coerceIn(1, 10),
                countdownSec = json.optInt("countdown_sec", SponsorConfig.DEFAULT_COUNTDOWN_SEC).coerceIn(3, 15),
                title = json.optString("title", "").ifBlank { fallbackCard.title },
                body = json.optString("body", "").ifBlank { fallbackCard.body },
                actionText = json.optString("action_text", "").ifBlank {
                    context.tr("点击卡片前往赞助支持", "Tap to support", "點擊卡片前往贊助支持")
                },
                actionUrl = json.optString("action_url", SponsorConfig.DEFAULT_AFDIAN_URL),
                afdianUrl = json.optString("afdian_url", SponsorConfig.DEFAULT_AFDIAN_URL),
                totalSupporters = json.optInt("total_supporters", 0).coerceAtLeast(0),
                topSponsors = parseLeaderboardArray(context, json.optJSONArray("top_sponsors"))
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun fetchLeaderboard(context: Context, limit: Int = 20): Result<LeaderboardResponse> = runCatching {
        val json = getJson(context, "/api/sponsor/leaderboard?limit=$limit", requireAuth = false)
        LeaderboardResponse(
            totalSupporters = json.optInt("total_supporters", 0).coerceAtLeast(0),
            leaderboard = parseLeaderboardArray(context, json.optJSONArray("leaderboard"))
        )
    }

    fun updateNickname(context: Context, rawNickname: String): Result<String> = runCatching {
        val clean = rawNickname.trim().take(20)
        require(clean.isNotEmpty()) { context.tr("昵称不能为空", "Nickname cannot be empty", "暱稱不能為空") }
        saveLocalNickname(context, clean)

        if (!isLoggedIn(context)) {
            error(
                context.tr(
                    "已保存在本地，登录账号后自动同步至排行榜",
                    "Saved locally. Sign in to sync with the leaderboard",
                    "已儲存於本機，登入帳號後自動同步至排行榜"
                )
            )
        }
        val resp = postJson(context, "/api/sponsor/nickname", JSONObject().apply { put("nickname", clean) }, requireAuth = true)
        fetchMeAndSync(context)
        resp.optString("nickname", clean)
    }

    fun activateCode(context: Context, rawCode: String, nickname: String? = null): Result<SupporterStatus> = runCatching {
        val cleaned = rawCode.trim()
        require(cleaned.length >= 6) {
            context.tr(
                "请输入有效的激活码（CSR-XXXX-XXXX-XXXX）或爱发电订单号",
                "Enter a valid CSR- code or Afdian order number",
                "請輸入有效的啟動碼（CSR-XXXX-XXXX-XXXX）或愛發電訂單號"
            )
        }
        require(isLoggedIn(context)) {
            context.tr(
                "请先在「我的」页面注册或登录账号，再兑换激活码（注册即送 30 天免打扰！）",
                "Please sign in or register in the Me tab first (+30 days free!)",
                "請先在「我的」頁面註冊或登入帳號，再兌換啟動碼（註冊即送 30 天免打擾！）"
            )
        }

        val isCode = cleaned.uppercase(Locale.US).startsWith("CSR-")
        val path = if (isCode) "/api/license/activate" else "/api/sponsor/claim-by-order"

        val req = JSONObject().apply {
            if (isCode) put("code", cleaned.uppercase(Locale.US)) else put("order_no", cleaned)
            put("device_hash", getAnonymousDeviceHash(context))
            put("device_name", getDeviceDisplayName())
            if (!nickname.isNullOrBlank()) put("nickname", nickname.trim().take(20))
        }
        val respJson = postJson(context, path, req, requireAuth = true)
        val acct = persistAccountAndLicense(context, respJson)

        val addedFen = respJson.optLong("added_amount_fen", 0L)
        if (addedFen > 0L) {
            appendLocalHistoryRecord(
                context,
                SponsorHistoryRecord(
                    timestampSec = System.currentTimeMillis() / 1000L,
                    maskedCode = if (isCode) "${cleaned.take(4)}****${cleaned.takeLast(4)}" else respJson.optString("claimed_code", cleaned.takeLast(6)),
                    tier = if (acct.lifetimeSlotsTotal > 0) "LIFETIME" else "TIMED",
                    amountFen = addedFen,
                    cumulativeAfterFen = acct.totalAmountFen,
                    source = if (isCode) "activation" else "order_claim"
                )
            )
        }
        getSupporterStatus(context).copy(
            totalAmountFen = acct.totalAmountFen,
            celebrationLevel = acct.celebrationLevel,
            levelTitle = acct.levelTitle,
            nickname = acct.nickname,
            lifetimeSlotsTotal = acct.lifetimeSlotsTotal
        )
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

    fun fetchSponsorHistory(context: Context): List<SponsorHistoryRecord> {
        val local = getLocalHistory(context)
        if (!isLoggedIn(context) || getServerBaseUrl(context).isEmpty()) return local
        return try {
            val resp = getJson(context, "/api/sponsor/history", requireAuth = true)
            val arr = resp.optJSONArray("records") ?: return local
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
            remote
        } catch (_: Throwable) {
            local
        }
    }

    fun clearLocalLicense(context: Context) {
        sp(context).edit().remove(KEY_LICENSE_TOKEN).apply()
    }

    fun getSupporterStatus(context: Context): SupporterStatus {
        val cached = getCachedAccount(context)
        val token = sp(context).getString(KEY_LICENSE_TOKEN, null)
        if (token != null) {
            val parsed = parseAndVerifyToken(context, token)
            if (parsed != null) return parsed
        }
        return SupporterStatus(
            isSupporter = false,
            totalAmountFen = cached?.totalAmountFen ?: 0L,
            celebrationLevel = cached?.celebrationLevel ?: 0,
            levelTitle = cached?.levelTitle ?: levelTitle(context, 0),
            nickname = cached?.nickname ?: getLocalNickname(context),
            lifetimeSlotsTotal = cached?.lifetimeSlotsTotal ?: 0
        )
    }

    private fun parseAndVerifyToken(context: Context, token: String): SupporterStatus? {
        return try {
            val parts = token.split(".")
            if (parts.size != 2) return null
            val payloadB64 = parts[0]
            val sigB64 = parts[1]

            val pubKeyB64 = SponsorConfig.PUBLIC_KEY_SPKI_B64.trim()
            val allowDebugCustomSkip = BuildConfig.DEBUG && getCustomServerBaseUrl(context).isNotEmpty()
            if (pubKeyB64.isNotEmpty() && !allowDebugCustomSkip) {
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
            val totalFen = json.optLong("totalAmountFen", 0L)
            val celebLevel = json.optInt("celebrationLevel", computeCelebrationLevel(totalFen))
            val slots = json.optInt("lifetimeSlots", (totalFen / LIFETIME_THRESHOLD_FEN).toInt())
            val nick = localizeDefaultNickname(context, json.optString("nickname", getLocalNickname(context)))

            val expiresAt = json.optLong("expiresAt", 0L)
            val nowSec = System.currentTimeMillis() / 1000L
            if (expiresAt > 0L && nowSec > expiresAt) {
                return SupporterStatus(
                    isSupporter = false,
                    totalAmountFen = totalFen,
                    celebrationLevel = celebLevel,
                    levelTitle = levelTitle(context, celebLevel),
                    nickname = nick,
                    lifetimeSlotsTotal = slots
                )
            }

            val tierLabel = when (tier) {
                "LIFETIME" -> context.tr("永久免打扰设备", "Lifetime Ad-Free", "永久免打擾裝置")
                "YEARLY" -> context.tr("年度免打扰设备", "Yearly Ad-Free", "年度免打擾裝置")
                else -> context.tr("限时免打扰设备", "Timed Ad-Free", "限時免打擾裝置")
            }
            SupporterStatus(
                isSupporter = true,
                tier = tier,
                tierLabel = tierLabel,
                expiresAtSec = expiresAt,
                totalAmountFen = totalFen,
                celebrationLevel = celebLevel,
                levelTitle = levelTitle(context, celebLevel),
                nickname = nick,
                lifetimeSlotsTotal = slots
            )
        } catch (_: Throwable) {
            null
        }
    }
}
