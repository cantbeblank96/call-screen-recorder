package com.callrecorder.screen.mux

import android.content.Context
import android.os.Build
import android.os.Environment
import com.callrecorder.screen.R
import com.callrecorder.screen.i18n.tr
import java.io.File

enum class PlanACompatLevel {
    SUPPORTED_WECHAT,      // Likely supports WeChat/App call recording
    CELLULAR_ONLY,         // Only supports carrier phone calls, NOT WeChat VoIP
    UNSUPPORTED            // No OEM call recording detected
}

data class PlanACompatReport(
    val level: PlanACompatLevel,
    val title: String,
    val detail: String
)

/**
 * Evaluates whether the current Android device supports Plan A (system-level WeChat call recording)
 * so users are clearly warned on devices that only record cellular calls or have no call recorder.
 */
object PlanACompatibilityChecker {

    fun check(context: Context): PlanACompatReport {
        val brand = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        val api = Build.VERSION.SDK_INT
        val root = Environment.getExternalStorageDirectory()

        // Direct filesystem evidence of dedicated app-call recording folders
        val appRecDirs = listOf(
            File(root, "MIUI/sound_recorder/app_rec"),
            File(root, "Record/App"),
            File(root, "Music/Recordings/App Recordings"),
            File(root, "Recordings/App Recordings")
        )
        if (appRecDirs.any { it.exists() && it.isDirectory }) {
            return PlanACompatReport(
                level = PlanACompatLevel.SUPPORTED_WECHAT,
                title = context.getString(R.string.plana_supported_dir_title),
                detail = context.getString(R.string.plana_supported_dir_detail)
            )
        }

        // Known OEM heuristics
        return when {
            brand.contains("honor") -> {
                if (api >= 33) {
                    PlanACompatReport(
                        level = PlanACompatLevel.SUPPORTED_WECHAT,
                        title = context.tr(
                            "⚠️ 请确认系统设置已开启微信应用通话录音",
                            "⚠️ Verify WeChat Call Recording in System Settings",
                            "⚠️ 請確認系統設定已開啟微信應用程式通話錄音"
                        ),
                        detail = context.tr(
                            "当前荣耀设备为 Android ${Build.VERSION.RELEASE}（API $api），部分 MagicOS 7+/8+ 机型支持应用通话录音；若系统设置里没有“应用通话录音”开关，请直接使用方案 B。",
                            "This Honor device runs Android ${Build.VERSION.RELEASE} (API $api). Some MagicOS 7+/8+ models support app call recording; if unavailable in system settings, use Plan B instead.",
                            "目前榮耀裝置為 Android ${Build.VERSION.RELEASE}（API $api），部分 MagicOS 7+/8+ 機型支援應用程式通話錄音；若系統設定裡沒有「應用程式通話錄音」開關，請直接使用方案 B。"
                        )
                    )
                } else {
                    PlanACompatReport(
                        level = PlanACompatLevel.CELLULAR_ONLY,
                        title = context.getString(R.string.plana_honor_old_title),
                        detail = context.getString(R.string.plana_honor_old_detail, "${Build.MANUFACTURER} ${Build.MODEL}", Build.VERSION.RELEASE, api)
                    )
                }
            }
            brand.contains("huawei") -> {
                if (api >= 31) {
                    PlanACompatReport(
                        level = PlanACompatLevel.SUPPORTED_WECHAT,
                        title = context.tr(
                            "⚠️ 请确认是否开启微信应用通话录音",
                            "⚠️ Verify WeChat Call Recording in System Settings",
                            "⚠️ 請確認是否開啟微信應用程式通話錄音"
                        ),
                        detail = context.tr(
                            "部分 HarmonyOS 新机型支持应用通话录音；若在系统设置里找不到微信通话录音选项，请改用方案 B。",
                            "Some newer HarmonyOS models support app call recording. If WeChat call recording is not in system settings, use Plan B instead.",
                            "部分 HarmonyOS 新機型支援應用程式通話錄音；若在系統設定裡找不到微信通話錄音選項，請改用方案 B。"
                        )
                    )
                } else {
                    PlanACompatReport(
                        level = PlanACompatLevel.CELLULAR_ONLY,
                        title = context.tr(
                            "⚠️ 当前机型方案 A 不可用于微信语音",
                            "⚠️ Plan A Does Not Support WeChat Calls on This Device",
                            "⚠️ 目前機型方案 A 不可用於微信語音"
                        ),
                        detail = context.tr(
                            "检测到华为设备底层为 Android ${Build.VERSION.RELEASE}（API $api），系统仅支持普通电话录音，不支持微信应用通话录音，请使用方案 B。",
                            "Huawei device detected on Android ${Build.VERSION.RELEASE} (API $api). System recording only supports cellular calls, not WeChat VoIP. Please use Plan B.",
                            "偵測到華為裝置底層為 Android ${Build.VERSION.RELEASE}（API $api），系統僅支援一般電話錄音，不支援微信應用程式通話錄音，請使用方案 B。"
                        )
                    )
                }
            }
            brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") -> {
                PlanACompatReport(
                    level = PlanACompatLevel.SUPPORTED_WECHAT,
                    title = context.tr(
                        "✅ 小米/红米国行通常支持应用通话录音",
                        "✅ Xiaomi / Redmi Usually Supports App Call Recording",
                        "✅ 小米／紅米陸版通常支援應用程式通話錄音"
                    ),
                    detail = context.tr(
                        "请在「录音机 → 设置 → 应用通话录音」中勾选微信并开启自动录音，即可配合方案 A 自动合成。",
                        "Enable WeChat auto-recording in Recorder → Settings → App Call Recording to auto-mux with Plan A.",
                        "請在「錄音機 → 設定 → 應用程式通話錄音」中勾選微信並開啟自動錄音，即可搭配方案 A 自動合成。"
                    )
                )
            }
            brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme") ||
                brand.contains("vivo") || brand.contains("iqoo") -> {
                PlanACompatReport(
                    level = PlanACompatLevel.SUPPORTED_WECHAT,
                    title = context.tr(
                        "✅ 请在系统设置开启应用通话录音",
                        "✅ Enable App Call Recording in System Settings",
                        "✅ 請在系統設定開啟應用程式通話錄音"
                    ),
                    detail = context.tr(
                        "主流 ColorOS / OriginOS 国行机型支持微信应用通话录音；开启自动录音后即可配合方案 A 使用。",
                        "Most ColorOS / OriginOS models support WeChat call recording. Enable auto-recording in system settings to use Plan A.",
                        "主流 ColorOS / OriginOS 陸版機型支援微信應用程式通話錄音；開啟自動錄音後即可搭配方案 A 使用。"
                    )
                )
            }
            else -> {
                val hasAnyDir = CallRecordingScanner.getExistingScanDirs(context).isNotEmpty()
                if (hasAnyDir) {
                    PlanACompatReport(
                        level = PlanACompatLevel.CELLULAR_ONLY,
                        title = context.tr(
                            "⚠️ 当前机型可能仅支持普通电话录音",
                            "⚠️ Device May Only Support Cellular Call Recording",
                            "⚠️ 目前機型可能僅支援一般電話錄音"
                        ),
                        detail = context.tr(
                            "未检测到明确的微信应用通话录音目录（${Build.MANUFACTURER} ${Build.MODEL}）。若录微信语音，推荐优先使用「方案 B · Shizuku 实时双录」。",
                            "No dedicated WeChat call recording folder detected (${Build.MANUFACTURER} ${Build.MODEL}). For WeChat calls, Plan B (Shizuku Realtime) is recommended.",
                            "未偵測到明確的微信應用程式通話錄音目錄（${Build.MANUFACTURER} ${Build.MODEL}）。若錄微信語音，推薦優先使用「方案 B · Shizuku 即時雙錄」。"
                        )
                    )
                } else {
                    PlanACompatReport(
                        level = PlanACompatLevel.UNSUPPORTED,
                        title = context.getString(R.string.plana_unsupported_title),
                        detail = context.getString(R.string.plana_unsupported_detail, "${Build.MANUFACTURER} ${Build.MODEL}", Build.VERSION.RELEASE)
                    )
                }
            }
        }
    }
}
