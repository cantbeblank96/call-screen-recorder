package com.callrecorder.screen.sponsor

/**
 * Compile-time defaults for the self-hosted sponsor & account backend.
 *
 * Connection resolution priority (handled by [EndpointResolver]):
 *   0. User manual override in "我的 → 后端服务器地址" (if non-empty)
 *   1. Built-in direct backend address (works immediately)
 *   2. Built-in official HTTPS domain (automatically takes over post-ICP)
 *   3. Encrypted + ECDSA-signed remote manifest (`config/endpoints.enc`) on GitHub
 *      fetched via multi-mirror fallback (raw.githubusercontent + jsDelivr CDNs)
 */
object SponsorConfig {
    // Official Afdian (爱发电) creator page URL
    const val DEFAULT_AFDIAN_URL: String = "https://afdian.com/a/hsukevin96"

    // Production ECDSA P-256 public key (SPKI Base64) generated on the cloud server.
    // Used BOTH for offline license verification AND tamper-proof `endpoints.enc` verification.
    const val PUBLIC_KEY_SPKI_B64: String =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEBZw7Q+6ENwmNSG1wqoXKR/J5XVJt/VgK009QYH0MfA0YwR50PTethPKUs2dtBMSmYOnsdm/6shcf4F99cxdayg=="

    // Built-in priority endpoint list: direct backend first, official HTTPS domain second.
    val BUILTIN_ENDPOINTS: List<String> = listOf(
        "http://119.29.41.11:8787",
        "https://csr-api.kevinhsu.cn"
    )

    // Multi-mirror URLs for the encrypted + ECDSA-signed fallback manifest (`config/endpoints.enc`)
    val REMOTE_ENDPOINTS_MIRRORS: List<String> = listOf(
        "https://raw.githubusercontent.com/cantbeblank96/call-screen-recorder/main/config/endpoints.enc",
        "https://cdn.jsdelivr.net/gh/cantbeblank96/call-screen-recorder@main/config/endpoints.enc",
        "https://fastly.jsdelivr.net/gh/cantbeblank96/call-screen-recorder@main/config/endpoints.enc"
    )

    // Salt for AES-256-GCM obfuscation layer (integrity is enforced by ECDSA P-256 signature)
    const val ENDPOINTS_AES_SALT: String = "CallScreenRecorder::Endpoints::v1::cantbeblank96"

    const val DEFAULT_MONTHLY_CAP: Int = 4
    const val DEFAULT_COUNTDOWN_SEC: Int = 5
}
