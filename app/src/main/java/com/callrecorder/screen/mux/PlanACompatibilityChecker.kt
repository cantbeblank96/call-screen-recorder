package com.callrecorder.screen.mux

import android.content.Context
import android.os.Build
import android.os.Environment
import com.callrecorder.screen.R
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
                        title = "⚠️ 请确认系统设置已开启微信应用通话录音",
                        detail = "当前荣耀设备为 Android ${Build.VERSION.RELEASE}（API $api），部分 MagicOS 7+/8+ 机型支持应用通话录音；若系统设置里没有“应用通话录音”开关，请直接使用方案 B。"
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
                        title = "⚠️ 请确认是否开启微信应用通话录音",
                        detail = "部分 HarmonyOS 新机型支持应用通话录音；若在系统设置里找不到微信通话录音选项，请改用方案 B。"
                    )
                } else {
                    PlanACompatReport(
                        level = PlanACompatLevel.CELLULAR_ONLY,
                        title = "⚠️ 当前机型方案 A 不可用于微信语音",
                        detail = "检测到华为设备底层为 Android ${Build.VERSION.RELEASE}（API $api），系统仅支持普通电话录音，不支持微信应用通话录音，请使用方案 B。"
                    )
                }
            }
            brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") -> {
                PlanACompatReport(
                    level = PlanACompatLevel.SUPPORTED_WECHAT,
                    title = "✅ 小米/红米国行通常支持应用通话录音",
                    detail = "请在「录音机 → 设置 → 应用通话录音」中勾选微信并开启自动录音，即可配合方案 A 自动合成。"
                )
            }
            brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme") ||
                brand.contains("vivo") || brand.contains("iqoo") -> {
                PlanACompatReport(
                    level = PlanACompatLevel.SUPPORTED_WECHAT,
                    title = "✅ 请在系统设置开启应用通话录音",
                    detail = "主流 ColorOS / OriginOS 国行机型支持微信应用通话录音；开启自动录音后即可配合方案 A 使用。"
                )
            }
            else -> {
                val hasAnyDir = CallRecordingScanner.getExistingScanDirs(context).isNotEmpty()
                if (hasAnyDir) {
                    PlanACompatReport(
                        level = PlanACompatLevel.CELLULAR_ONLY,
                        title = "⚠️ 当前机型可能仅支持普通电话录音",
                        detail = "未检测到明确的微信应用通话录音目录（${Build.MANUFACTURER} ${Build.MODEL}）。若录微信语音，推荐优先使用「方案 B · Shizuku 实时双录」。"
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
