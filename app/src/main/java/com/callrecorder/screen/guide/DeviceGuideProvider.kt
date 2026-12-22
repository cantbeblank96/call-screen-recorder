package com.callrecorder.screen.guide

import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.Settings
import com.callrecorder.screen.mux.PlanACompatLevel
import com.callrecorder.screen.mux.PlanACompatibilityChecker
import com.callrecorder.screen.shizuku.ShizukuInstaller
import com.callrecorder.screen.shizuku.ShizukuSetupStage

enum class GuideActionType {
    NONE,
    INSTALL_SHIZUKU,
    OPEN_SHIZUKU,
    AUTH_SHIZUKU,
    OPEN_DEV_OPTIONS,
    OPEN_ABOUT_PHONE,
    OPEN_STARTUP_MANAGER,
    OPEN_SHIZUKU_APP_INFO,
    OPEN_SELF_APP_INFO,
    OPEN_OVERLAY_PERMISSION,
    OPEN_ALL_FILES_PERMISSION
}

data class GuideStep(
    val number: Int,
    val title: String,
    val description: String,
    val isDone: Boolean = false,
    val badgeText: String? = null,
    val actionLabel: String? = null,
    val actionType: GuideActionType = GuideActionType.NONE
)

data class DeviceGuideProfile(
    val brandKey: String,
    val brandDisplayName: String,
    val recommendedPlanSummary: String,
    val highlightTip: String,
    val steps: List<GuideStep>
)

/**
 * Generates tailored, menu-accurate step-by-step setup instructions for the user's
 * specific Android manufacturer and OS version, with live completion checks and
 * one-tap shortcuts to the exact system settings pages.
 */
object DeviceGuideProvider {

    val ALL_BRAND_KEYS = listOf(
        "honor" to "荣耀（MagicUI / MagicOS）",
        "huawei" to "华为（EMUI / HarmonyOS）",
        "xiaomi" to "小米 / 红米（HyperOS / MIUI）",
        "oppo" to "OPPO / 一加 / realme（ColorOS）",
        "vivo" to "vivo / iQOO（OriginOS）",
        "generic" to "三星 / Pixel / 原生 Android"
    )

    fun detectCurrentBrandKey(): String {
        val raw = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        return when {
            raw.contains("honor") -> "honor"
            raw.contains("huawei") -> "huawei"
            raw.contains("xiaomi") || raw.contains("redmi") || raw.contains("poco") -> "xiaomi"
            raw.contains("oppo") || raw.contains("oneplus") || raw.contains("realme") -> "oppo"
            raw.contains("vivo") || raw.contains("iqoo") -> "vivo"
            else -> "generic"
        }
    }

    fun buildGuide(context: Context, brandKeyOverride: String? = null): DeviceGuideProfile {
        val brandKey = brandKeyOverride ?: detectCurrentBrandKey()
        val isCurrentDevice = (brandKeyOverride == null || brandKeyOverride == detectCurrentBrandKey())
        val api = Build.VERSION.SDK_INT

        val devEnabled = isDeveloperOptionsEnabled(context)
        val overlayGranted = Settings.canDrawOverlays(context)
        val shizukuStage = ShizukuInstaller.getStage(context)
        val allFilesGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else true
        val planACompat = PlanACompatibilityChecker.check(context)

        val steps = mutableListOf<GuideStep>()
        var seq = 1

        // Step 1: Install Shizuku (common)
        val shizukuInstalled = shizukuStage != ShizukuSetupStage.NOT_INSTALLED
        steps.add(
            GuideStep(
                number = seq++,
                title = "安装辅助组件 Shizuku（离线内置包）",
                description = "本 App 已内置官方 Shizuku 安装包，无需翻墙或去网盘找包，点右侧按钮即可直接拉起安装。",
                isDone = shizukuInstalled,
                badgeText = if (shizukuInstalled) "已安装" else "待完成",
                actionLabel = if (shizukuInstalled) "打开 Shizuku" else "一键安装 Shizuku",
                actionType = if (shizukuInstalled) GuideActionType.OPEN_SHIZUKU else GuideActionType.INSTALL_SHIZUKU
            )
        )

        // Step 2+: Brand-specific Developer Options, Activation & Keep-Alive steps
        when (brandKey) {
            "honor" -> {
                val isLegacyMagic = isCurrentDevice && api <= 32
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "开启荣耀开发者选项与「仅充电模式 ADB」",
                        description = buildString {
                            append("1. 若未开启开发者选项，先点“关于手机”连续点击「版本号」7 次。\n")
                            append("2. 进入「开发人员选项」，打开【USB 调试】。\n")
                            append("3. ⚠️ 必开防掉线开关：打开【“仅充电”模式下允许 ADB 调试】！不开此开关，拔掉数据线后 Shizuku 会立即停止运行。")
                        },
                        isDone = devEnabled,
                        badgeText = if (devEnabled) "已开开发者模式" else "去开启",
                        actionLabel = if (devEnabled) "直达开发人员选项" else "直达关于手机",
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "关闭应用启动「自动管理」防止后台被杀",
                        description = "进入「设置 → 应用 → 应用启动管理」：\n" +
                            "• 找到 Shizuku 与 通话录屏助手；\n" +
                            "• ⚠️ 不要点文字，直接点击右侧蓝色总开关将其关闭；\n" +
                            "• 底部自动弹出三个开关（允许自启动 / 允许关联启动 / 允许后台活动），保持全开点确定即可。",
                        actionLabel = "直达应用启动管理",
                        actionType = GuideActionType.OPEN_STARTUP_MANAGER
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = if (isLegacyMagic) "启动 Shizuku 服务（MagicUI 6.x 专属方式）" else "启动 Shizuku 服务",
                        description = if (isLegacyMagic) {
                            "荣耀 MagicUI 6.x 隐藏了原生无线调试入口，且直接插线启动后拔线容易被系统终止。最省事防掉线方式：\n" +
                                "• 方式 A（推荐 · 绿色一键包）：让手机与电脑连同一 Wi-Fi，USB 选「仅充电」，解压并双击 Release 里的「一键安装激活包」→ 按提示先拔线再无线启动；\n" +
                                "• 拔线掉线秒救技巧：只要已用脚本开启过 5555 无线端口，哪怕拔线瞬间 Shizuku 停了，也无需再连电脑！直接打开 Shizuku App，界面会出现内置的「5555 端口启动」选项，在手机上点一下即可一键原地拉起（重启前一直有效）；\n" +
                                "• 方式 B（免电脑）：用另一台安卓手机装「甲壳虫 ADB 助手」，两机连线 3 秒激活。"
                        } else {
                            "• 若开发人员选项中有【无线调试】：打开无线调试 → 使用配对码配对设备 → 在 Shizuku 通知栏填入 6 位配对码即可免电脑启动；\n" +
                                "• 若找不到无线调试入口：用 Release 里的「一键安装激活包」通过 5555 端口脱线启动；若拔线后停止，直接打开 Shizuku 点击界面里出现的「5555」启动选项即可原地拉起，无需重连电脑（重启前有效）。"
                        },
                        isDone = shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY,
                        badgeText = if (shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY) "运行中" else "未运行",
                        actionLabel = "打开 Shizuku",
                        actionType = GuideActionType.OPEN_SHIZUKU
                    )
                )
            }

            "huawei" -> {
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "开启华为开发者选项与「仅充电模式 ADB」",
                        description = "1. 在「关于手机」连续点击【版本号】7 次开启开发者模式。\n" +
                            "2. 在「开发人员选项」中打开【USB 调试】和【“仅充电”模式下允许 ADB 调试】（⚠️ 拔线防 Shizuku 停止必开）。",
                        isDone = devEnabled,
                        badgeText = if (devEnabled) "已开开发者模式" else "去开启",
                        actionLabel = if (devEnabled) "直达开发人员选项" else "直达关于手机",
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "配置应用启动管理（防杀后台）",
                        description = "在「应用启动管理」中找到 Shizuku 和 通话录屏助手，点击右侧蓝色总开关将其关闭，并在底部弹窗中保持「允许自启动 / 关联启动 / 后台活动」全部开启。",
                        actionLabel = "直达应用启动管理",
                        actionType = GuideActionType.OPEN_STARTUP_MANAGER
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "启动 Shizuku 服务",
                        description = "若系统版本有【无线调试】可直接配对激活；若无入口，连接电脑运行一次一键激活脚本（开启 5555 端口），拔线后若发现 Shizuku 停止，无需重连电脑——直接打开 Shizuku 点击界面里的「5555」启动选项即可一键原地拉起（手机重启前均有效）。\n" +
                            "注：底层为 Android 10 的早期老机型（如 P20）因系统权限限制不支持方案 B。",
                        isDone = shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY,
                        badgeText = if (shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY) "运行中" else "未运行",
                        actionLabel = "打开 Shizuku",
                        actionType = GuideActionType.OPEN_SHIZUKU
                    )
                )
            }

            "xiaomi" -> {
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "开启小米开发者选项与无线调试（免电脑）",
                        description = "1. 在「我的设备 → 全部参数与信息」连续点击【OS 版本 / MIUI 版本】7 次。\n" +
                            "2. 在「更多设置 → 开发者选项」打开【USB 调试】和【无线调试】（若遇到权限拦截，顺手打开底部的【USB 调试（安全设置）】）。",
                        isDone = devEnabled,
                        badgeText = if (devEnabled) "已开开发者模式" else "去开启",
                        actionLabel = if (devEnabled) "直达开发者选项" else "直达关于手机",
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "无线配对启动 Shizuku（全程免电脑）",
                        description = "打开 Shizuku → 点「配对」→ 切到开发者选项的「无线调试 → 使用配对码配对设备」→ 下拉通知栏填入 6 位配对码 → 返回 Shizuku 点「启动」。",
                        isDone = shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY,
                        badgeText = if (shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY) "运行中" else "未运行",
                        actionLabel = "打开 Shizuku",
                        actionType = GuideActionType.OPEN_SHIZUKU
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "（可选）小米专属：直接免 Shizuku 用方案 A",
                        description = "小米/红米国行自带「微信应用通话录音」！打开系统【录音机 → 右上角设置 → 应用通话录音】勾选微信并开启自动录音，再给本 App 授予文件访问权限，即可零 Shizuku 戴蓝牙耳机无损合成！",
                        isDone = allFilesGranted,
                        badgeText = if (allFilesGranted) "已授文件权限" else "可选增强",
                        actionLabel = "授权访问录音目录",
                        actionType = GuideActionType.OPEN_ALL_FILES_PERMISSION
                    )
                )
            }

            "oppo" -> {
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "开启 ColorOS 无线调试与「禁止权限监控」",
                        description = "1. 在「关于本机 → 版本信息」连续点击【版本号】7 次。\n" +
                            "2. 进入「其他设置 → 开发者选项」，打开【无线调试】。\n" +
                            "3. ⚠️ ColorOS 关键开关：滑到开发者选项最底部，务必打开【禁止权限监控】，否则 Shizuku 调用可能失效！",
                        isDone = devEnabled,
                        badgeText = if (devEnabled) "已开开发者模式" else "去开启",
                        actionLabel = if (devEnabled) "直达开发者选项" else "直达关于手机",
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "无线配对启动 Shizuku（免电脑）",
                        description = "打开 Shizuku 点「配对」，在无线调试中选择「使用配对码配对设备」，通知栏输入 6 位配对码后回到 Shizuku 点「启动」。",
                        isDone = shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY,
                        badgeText = if (shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY) "运行中" else "未运行",
                        actionLabel = "打开 Shizuku",
                        actionType = GuideActionType.OPEN_SHIZUKU
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "允许后台完全运行（防自动监听中断）",
                        description = "在「通话录屏助手」应用详情 → 耗电管理中，开启【允许完全后台行为】与【允许应用自启动】。",
                        actionLabel = "直达本 App 详情",
                        actionType = GuideActionType.OPEN_SELF_APP_INFO
                    )
                )
            }

            "vivo" -> {
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "开启 OriginOS 无线调试（免电脑）",
                        description = "1. 进入「系统管理 → 关于手机 → 版本信息」，连续点击【软件版本号】7 次。\n" +
                            "2. 进入「开发者选项」打开【无线调试】。",
                        isDone = devEnabled,
                        badgeText = if (devEnabled) "已开开发者模式" else "去开启",
                        actionLabel = if (devEnabled) "直达开发者选项" else "直达关于手机",
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "无线配对启动 Shizuku",
                        description = "打开 Shizuku 点「配对」→ 在无线调试中点「使用配对码配对设备」→ 通知栏输入 6 位配对码 → 返回 Shizuku 点「启动」。",
                        isDone = shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY,
                        badgeText = if (shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY) "运行中" else "未运行",
                        actionLabel = "打开 Shizuku",
                        actionType = GuideActionType.OPEN_SHIZUKU
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "允许后台高耗电（防杀后台）",
                        description = "进入「设置 → 电池 → 后台耗电管理」，将「通话录屏助手」设为【允许后台高耗电】。",
                        actionLabel = "直达本 App 详情",
                        actionType = GuideActionType.OPEN_SELF_APP_INFO
                    )
                )
            }

            else -> {
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "开启开发者选项与无线调试（免电脑）",
                        description = "1. 进入「设置 → 关于手机」，连续点击【版本号】7 次。\n" +
                            "2. 进入「系统 → 开发者选项」，打开【无线调试】。",
                        isDone = devEnabled,
                        badgeText = if (devEnabled) "已开开发者模式" else "去开启",
                        actionLabel = if (devEnabled) "直达开发者选项" else "直达关于手机",
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = "无线配对启动 Shizuku",
                        description = "打开 Shizuku 点「配对」，进入无线调试点「使用配对码配对设备」，在通知栏填入 6 位配对码后回到 Shizuku 点「启动」。",
                        isDone = shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY,
                        badgeText = if (shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY) "运行中" else "未运行",
                        actionLabel = "打开 Shizuku",
                        actionType = GuideActionType.OPEN_SHIZUKU
                    )
                )
            }
        }

        // Common Final Steps: Authorize Shizuku + Enable Floating Overlay
        val shizukuReady = shizukuStage == ShizukuSetupStage.READY
        steps.add(
            GuideStep(
                number = seq++,
                title = "授权「通话录屏助手」使用 Shizuku",
                description = "Shizuku 启动成功后，点击右侧按钮并选择「始终允许」，即可启用方案 B 微信实时带声录屏与回溯录制。",
                isDone = shizukuReady,
                badgeText = if (shizukuReady) "已授权" else "待授权",
                actionLabel = if (shizukuReady) "已完成" else "一键授权 Shizuku",
                actionType = if (shizukuReady) GuideActionType.NONE else GuideActionType.AUTH_SHIZUKU
            )
        )

        steps.add(
            GuideStep(
                number = seq++,
                title = "开启悬浮窗权限（回溯录制强烈推荐）",
                description = "开启「显示在其他应用上层」后，微信聊天时桌面会出现可拖动小悬浮球，随时一键点「保存」锁定前 N 分钟回溯视频，挂断未点保存也会弹出确认框防遗漏。",
                isDone = overlayGranted,
                badgeText = if (overlayGranted) "已开启" else "推荐开启",
                actionLabel = if (overlayGranted) "已开启" else "直达悬浮窗设置",
                actionType = if (overlayGranted) GuideActionType.NONE else GuideActionType.OPEN_OVERLAY_PERMISSION
            )
        )

        val brandDisplay = ALL_BRAND_KEYS.firstOrNull { it.first == brandKey }?.second ?: "通用安卓设备"
        val recommendedSummary = if (isCurrentDevice) {
            val planHint = if (planACompat.level == PlanACompatLevel.SUPPORTED_WECHAT) {
                "本机同时适合方案 B（实时双录 + 回溯）与方案 A（系统微信录音合成）"
            } else {
                "本机不支持微信系统通话录音，推荐直接使用【方案 B · Shizuku 实时双录】"
            }
            "已自动识别本机：${Build.MANUFACTURER} ${Build.MODEL}（Android ${Build.VERSION.RELEASE} / API $api）\n$planHint"
        } else {
            "当前正在浏览「$brandDisplay」的参考配置步骤（非本机品牌）"
        }

        val highlightTip = when (brandKey) {
            "honor", "huawei" -> "核心避坑：务必打开「“仅充电”模式下允许 ADB 调试」并关闭应用启动管理总开关；若已开 5555 端口后拔线停运，直接在 Shizuku 内点「5555」按钮即可免电脑一键拉起（重启前有效）。"
            "xiaomi" -> "贴心提示：小米国行既可免电脑无线调试用方案 B，也能在系统录音机里开微信录音直接用方案 A。"
            "oppo" -> "核心避坑：ColorOS 务必在开发者选项最底部开启「禁止权限监控」。"
            "vivo" -> "贴心提示：建议在电池管理中将本 App 设为「允许后台高耗电」，保证通话监听不断线。"
            else -> "贴心提示：Android 11+ 原生无线调试全程免电脑，配对一次即可使用。"
        }

        return DeviceGuideProfile(
            brandKey = brandKey,
            brandDisplayName = brandDisplay,
            recommendedPlanSummary = recommendedSummary,
            highlightTip = highlightTip,
            steps = steps
        )
    }

    private fun isDeveloperOptionsEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        } catch (_: Throwable) {
            false
        }
    }
}
