package com.callrecorder.screen.sponsor

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.util.Base64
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

data class RemoteSponsorCard(
    val enabled: Boolean,
    val monthlyCap: Int,
    val countdownSec: Int,
    val title: String,
    val body: String,
    val actionText: String,
    val actionUrl: String,
    val afdianUrl: String
)

data class SupporterStatus(
    val isSupporter: Boolean,
    val tier: String = "",
    val tierLabel: String = "",
    val expiresAtSec: Long = 0L,
    val maskedCode: String = ""
)

/**
 * Manages:
 * 1. Anonymous irreversible device hash (SHA-256 of ANDROID_ID — no phone number or PII)
 * 2. Monthly sponsor splash view cap (at most 4 views per calendar month)
 * 3. Offline ECDSA P-256 verification of signed license tokens issued by the self-hosted server
 * 4. Activation requests against POST /api/license/activate
 */
object SponsorManager {

    private const val PREF_NAME = "call_recorder_sponsor_prefs"
    private const val KEY_SERVER_URL = "custom_server_url"
    private const val KEY_LICENSE_TOKEN = "license_token"
    private const val KEY_VIEW_MONTH = "sponsor_view_month"
    private const val KEY_VIEW_COUNT = "sponsor_view_count"

    private fun sp(context: Context) = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getServerBaseUrl(context: Context): String {
        val custom = sp(context).getString(KEY_SERVER_URL, null)?.trim()
        val chosen = if (!custom.isNullOrEmpty()) custom else SponsorConfig.DEFAULT_SERVER_BASE_URL
        return chosen.trimEnd('/')
    }

    fun setCustomServerBaseUrl(context: Context, url: String?) {
        sp(context).edit().putString(KEY_SERVER_URL, url?.trim()?.trimEnd('/') ?: "").apply()
    }

    @SuppressLint("HardwareIds")
    fun getAnonymousDeviceHash(context: Context): String {
        val rawId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
        val digest = MessageDigest.getInstance("SHA-256").digest("csr-v1:$rawId".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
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
                "每个自然月最多展示 4 次赞助提示页，看满 4 次本月不再打扰；也可以通过爱发电小额打赏免去展示（¥1/3个月 · ¥3/1年 · ¥10/永久免打扰）。",
            actionText = "前往爱发电支持作者（¥1 起免打扰）",
            actionUrl = SponsorConfig.DEFAULT_AFDIAN_URL,
            afdianUrl = SponsorConfig.DEFAULT_AFDIAN_URL
        )
    }

    /**
     * Fetches sponsor card config from the self-hosted server.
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
                actionText = json.optString("action_text", "前往爱发电支持作者"),
                actionUrl = json.optString("action_url", SponsorConfig.DEFAULT_AFDIAN_URL),
                afdianUrl = json.optString("afdian_url", SponsorConfig.DEFAULT_AFDIAN_URL)
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Calls POST /api/license/activate on the self-hosted server, verifies the returned ECDSA token,
     * and stores it locally for offline verification.
     */
    fun activateCode(context: Context, rawCode: String): Result<SupporterStatus> {
        return runCatching {
            val code = rawCode.trim().uppercase(Locale.US)
            require(code.length >= 6) { "请输入有效的激活码（如 CSR-XXXX-XXXX-XXXX）" }

            val baseUrl = getServerBaseUrl(context)
            require(baseUrl.isNotEmpty()) { "尚未配置个人服务器地址（可在设置页填入你的后端域名进行测试）" }

            val deviceHash = getAnonymousDeviceHash(context)
            val reqJson = JSONObject().apply {
                put("code", code)
                put("device_hash", deviceHash)
            }.toString()

            val conn = (URL("$baseUrl/api/license/activate").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6000
                readTimeout = 6000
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
            parsed
        }
    }

    fun clearLocalLicense(context: Context) {
        sp(context).edit().remove(KEY_LICENSE_TOKEN).apply()
    }

    fun getSupporterStatus(context: Context): SupporterStatus {
        val token = sp(context).getString(KEY_LICENSE_TOKEN, null) ?: return SupporterStatus(isSupporter = false)
        return parseAndVerifyToken(context, token) ?: SupporterStatus(isSupporter = false)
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

            val expiresAt = json.optLong("expiresAt", 0L)
            val nowSec = System.currentTimeMillis() / 1000L
            if (expiresAt > 0L && nowSec > expiresAt) {
                return SupporterStatus(isSupporter = false)
            }

            val tier = json.optString("tier", "QUARTERLY")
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
                maskedCode = masked
            )
        } catch (_: Throwable) {
            null
        }
    }
}
