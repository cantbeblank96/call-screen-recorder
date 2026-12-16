package com.callrecorder.screen.sponsor

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Resilient multi-tier backend endpoint resolver with:
 *   0. User manual override (if set in Settings/Me)
 *   1. Cached healthy endpoint (6-hour TTL -> 0ms extra latency in steady state)
 *   2. Built-in priority list (Direct IP:8787 -> Official HTTPS subdomain)
 *   3. Encrypted (AES-256-GCM) + ECDSA P-256 signed remote manifest (`config/endpoints.enc`)
 *      from GitHub with jsDelivr CDN mirrors for mainland China reliability.
 */
object EndpointResolver {

    private const val PREF_NAME = "csr_endpoint_cache"
    private const val KEY_ACTIVE_URL = "active_url"
    private const val KEY_ACTIVE_TS = "active_ts_ms"
    private const val KEY_ACTIVE_SOURCE = "active_source"
    private const val KEY_REMOTE_AFDIAN_URL = "remote_afdian_url"

    private const val CACHE_TTL_MS = 6L * 3600L * 1000L
    private const val PROBE_TIMEOUT_MS = 2800
    private const val REMOTE_FETCH_TIMEOUT_MS = 4500

    private val resolveLock = Any()

    data class DecryptedManifest(
        val endpoints: List<String>,
        val afdianUrl: String
    )

    private fun sp(context: Context) = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getCachedActiveUrl(context: Context): String? =
        sp(context).getString(KEY_ACTIVE_URL, null)?.takeIf { it.isNotBlank() }

    fun getCachedActiveSource(context: Context): String =
        sp(context).getString(KEY_ACTIVE_SOURCE, "auto") ?: "auto"

    fun getCachedRemoteAfdianUrl(context: Context): String? =
        sp(context).getString(KEY_REMOTE_AFDIAN_URL, null)?.takeIf { it.isNotBlank() }

    fun invalidateCache(context: Context) {
        sp(context).edit()
            .remove(KEY_ACTIVE_URL)
            .remove(KEY_ACTIVE_TS)
            .apply()
    }

    /**
     * Resolves a reachable backend base URL synchronously (MUST be called off the main thread).
     * If [forceRefresh] is true, ignores cached healthy URL and re-probes in strict priority order.
     */
    fun resolveActiveEndpoint(context: Context, forceRefresh: Boolean = false): String {
        // Tier 0: Explicit manual override always wins
        val manual = SponsorManager.getCustomServerBaseUrl(context)
        if (manual.isNotEmpty()) return manual

        synchronized(resolveLock) {
            // Fast path: reuse recently verified healthy endpoint
            if (!forceRefresh) {
                val cached = sp(context).getString(KEY_ACTIVE_URL, null)?.trimEnd('/')
                val cachedAt = sp(context).getLong(KEY_ACTIVE_TS, 0L)
                if (!cached.isNullOrEmpty() && (System.currentTimeMillis() - cachedAt) < CACHE_TTL_MS) {
                    return cached
                }
            }

            // Tier 1 & 2: Built-in priority list (direct backend first, official HTTPS domain second)
            for ((idx, candidate) in SponsorConfig.BUILTIN_ENDPOINTS.withIndex()) {
                val norm = candidate.trim().trimEnd('/')
                if (norm.isEmpty()) continue
                if (probeHealth(norm)) {
                    val src = if (idx == 0) "direct" else "domain"
                    saveActive(context, norm, src)
                    return norm
                }
            }

            // Tier 3: Fetch encrypted + ECDSA-signed `config/endpoints.enc` via multi-mirror GitHub/CDN
            val manifest = fetchRemoteEncryptedManifest()
            if (manifest != null) {
                if (manifest.afdianUrl.isNotBlank()) {
                    sp(context).edit().putString(KEY_REMOTE_AFDIAN_URL, manifest.afdianUrl).apply()
                }
                for (candidate in manifest.endpoints) {
                    val norm = candidate.trim().trimEnd('/')
                    if (norm.isEmpty()) continue
                    if (probeHealth(norm)) {
                        saveActive(context, norm, "github_encrypted")
                        return norm
                    }
                }
                // Even if health probe failed transiently (e.g., offline), remember first signed endpoint
                manifest.endpoints.firstOrNull()?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let {
                    return it
                }
            }

            // Last resort fallback (never returns empty while built-ins exist)
            return sp(context).getString(KEY_ACTIVE_URL, null)?.takeIf { it.isNotBlank() }
                ?: SponsorConfig.BUILTIN_ENDPOINTS.firstOrNull()?.trimEnd('/')
                ?: ""
        }
    }

    private fun saveActive(context: Context, url: String, source: String) {
        sp(context).edit()
            .putString(KEY_ACTIVE_URL, url)
            .putLong(KEY_ACTIVE_TS, System.currentTimeMillis())
            .putString(KEY_ACTIVE_SOURCE, source)
            .apply()
    }

    fun probeHealth(baseUrl: String): Boolean {
        return try {
            val conn = (URL("$baseUrl/api/health").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = PROBE_TIMEOUT_MS
                readTimeout = PROBE_TIMEOUT_MS
                instanceFollowRedirects = true
            }
            val code = conn.responseCode
            val body = if (code in 200..299) {
                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }
            conn.disconnect()
            code in 200..299 && JSONObject(body).optString("status") == "ok"
        } catch (_: Throwable) {
            false
        }
    }

    private fun fetchRemoteEncryptedManifest(): DecryptedManifest? {
        for (mirrorUrl in SponsorConfig.REMOTE_ENDPOINTS_MIRRORS) {
            val raw = fetchText(mirrorUrl) ?: continue
            val parsed = decryptAndVerifyManifest(raw)
            if (parsed != null && parsed.endpoints.isNotEmpty()) {
                return parsed
            }
        }
        return null
    }

    private fun fetchText(url: String): String? {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = REMOTE_FETCH_TIMEOUT_MS
                readTimeout = REMOTE_FETCH_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("Cache-Control", "no-cache")
            }
            val code = conn.responseCode
            val text = if (code in 200..299) {
                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            } else {
                null
            }
            conn.disconnect()
            text?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Decrypts `CSRE1.<base64(nonce12 || ciphertext || gcmTag16)>` using AES-256-GCM
     * AND strictly verifies the inner ECDSA P-256 signature against [SponsorConfig.PUBLIC_KEY_SPKI_B64].
     */
    fun decryptAndVerifyManifest(blob: String): DecryptedManifest? {
        return try {
            val clean = blob.trim()
            if (!clean.startsWith("CSRE1.")) return null
            val rawBytes = Base64.decode(clean.removePrefix("CSRE1."), Base64.DEFAULT)
            if (rawBytes.size <= 12 + 16) return null

            val nonce = rawBytes.copyOfRange(0, 12)
            val cipherAndTag = rawBytes.copyOfRange(12, rawBytes.size)
            val aesKeyBytes = MessageDigest.getInstance("SHA-256")
                .digest(SponsorConfig.ENDPOINTS_AES_SALT.toByteArray(Charsets.UTF_8))

            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(aesKeyBytes, "AES"),
                    GCMParameterSpec(128, nonce)
                )
                updateAAD("CSRE1".toByteArray(Charsets.US_ASCII))
            }
            val plainBytes = cipher.doFinal(cipherAndTag)
            val envelope = JSONObject(String(plainBytes, Charsets.UTF_8))
            val payloadB64 = envelope.optString("p", "")
            val sigB64 = envelope.optString("s", "")
            if (payloadB64.isEmpty() || sigB64.isEmpty()) return null

            // Mandatory ECDSA P-256 anti-tamper verification
            val pubKeyB64 = SponsorConfig.PUBLIC_KEY_SPKI_B64.trim()
            if (pubKeyB64.isEmpty()) return null
            val pubBytes = Base64.decode(pubKeyB64, Base64.DEFAULT)
            val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pubBytes))
            val sigBytes = Base64.decode(sigB64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val verifier = Signature.getInstance("SHA256withECDSA").apply {
                initVerify(pubKey)
                update(payloadB64.toByteArray(Charsets.US_ASCII))
            }
            if (!verifier.verify(sigBytes)) return null

            val payloadJson = JSONObject(
                String(
                    Base64.decode(payloadB64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING),
                    Charsets.UTF_8
                )
            )
            val arr = payloadJson.optJSONArray("endpoints") ?: return null
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val u = arr.optString(i, "").trim().trimEnd('/')
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    list.add(u)
                }
            }
            val afdian = payloadJson.optString("afdian_url", "").trim()
            DecryptedManifest(endpoints = list, afdianUrl = afdian)
        } catch (_: Throwable) {
            null
        }
    }
}
