package com.callrecorder.screen.guide

import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.Settings
import com.callrecorder.screen.i18n.tr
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

    fun allBrandChoices(context: Context): List<Pair<String, String>> = listOf(
        "honor" to context.tr("荣耀（MagicUI / MagicOS）", "HONOR (MagicUI / MagicOS)", "榮耀（MagicUI / MagicOS）"),
        "huawei" to context.tr("华为（EMUI / HarmonyOS）", "HUAWEI (EMUI / HarmonyOS)", "華為（EMUI / HarmonyOS）"),
        "xiaomi" to context.tr("小米 / 红米（HyperOS / MIUI）", "Xiaomi / Redmi (HyperOS / MIUI)", "小米 / 紅米（HyperOS / MIUI）"),
        "oppo" to context.tr("OPPO / 一加 / realme（ColorOS）", "OPPO / OnePlus / realme (ColorOS)", "OPPO / 一加 / realme（ColorOS）"),
        "vivo" to context.tr("vivo / iQOO（OriginOS）", "vivo / iQOO (OriginOS)", "vivo / iQOO（OriginOS）"),
        "generic" to context.tr("三星 / Pixel / 原生 Android", "Samsung / Pixel / Stock Android", "三星 / Pixel / 原生 Android")
    )

    fun brandDisplayName(context: Context, brandKey: String): String =
        allBrandChoices(context).firstOrNull { it.first == brandKey }?.second
            ?: context.tr("通用安卓设备", "Generic Android Device", "通用 Android 裝置")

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

        val devBadge = if (devEnabled) {
            context.tr("已开开发者模式", "Dev Mode On", "已開開發者模式")
        } else {
            context.tr("去开启", "To Enable", "去開啟")
        }
        val devActionHonorHuawei = if (devEnabled) {
            context.tr("直达开发人员选项", "Developer Options", "前往開發人員選項")
        } else {
            context.tr("直达关于手机", "About Phone", "前往關於手機")
        }
        val devActionGeneric = if (devEnabled) {
            context.tr("直达开发者选项", "Developer Options", "前往開發者選項")
        } else {
            context.tr("直达关于手机", "About Phone", "前往關於手機")
        }
        val shizukuRunning = shizukuStage == ShizukuSetupStage.RUNNING_NOT_AUTHORIZED || shizukuStage == ShizukuSetupStage.READY
        val shizukuRunBadge = if (shizukuRunning) {
            context.tr("运行中", "Running", "執行中")
        } else {
            context.tr("未运行", "Stopped", "未執行")
        }
        val openShizukuLabel = context.tr("打开 Shizuku", "Open Shizuku", "開啟 Shizuku")

        // Step 1: Install Shizuku (common)
        val shizukuInstalled = shizukuStage != ShizukuSetupStage.NOT_INSTALLED
        steps.add(
            GuideStep(
                number = seq++,
                title = context.tr(
                    "安装辅助组件 Shizuku（离线内置包）",
                    "Install Shizuku (Bundled Offline APK)",
                    "安裝輔助元件 Shizuku（離線內建包）"
                ),
                description = context.tr(
                    "本 App 已内置官方 Shizuku 安装包，无需翻墙或去网盘找包，点右侧按钮即可直接拉起安装。",
                    "The official Shizuku APK is bundled inside this app—no extra downloads needed. Tap the button below to install it directly.",
                    "本 App 已內建官方 Shizuku 安裝包，無須額外搜尋下載，點擊下方按鈕即可直接啟動安裝。"
                ),
                isDone = shizukuInstalled,
                badgeText = if (shizukuInstalled) {
                    context.tr("已安装", "Installed", "已安裝")
                } else {
                    context.tr("待完成", "Pending", "待完成")
                },
                actionLabel = if (shizukuInstalled) {
                    openShizukuLabel
                } else {
                    context.tr("一键安装 Shizuku", "Install Shizuku", "一鍵安裝 Shizuku")
                },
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
                        title = context.tr(
                            "开启荣耀开发者选项与「仅充电模式 ADB」",
                            "Enable Developer Options & Charge-Only ADB",
                            "開啟榮耀開發者選項與「僅充電模式 ADB」"
                        ),
                        description = context.tr(
                            "1. 若未开启开发者选项，先点“关于手机”连续点击「版本号」7 次。\n" +
                                "2. 进入「开发人员选项」，打开【USB 调试】。\n" +
                                "3. ⚠️ 必开防掉线开关：打开【“仅充电”模式下允许 ADB 调试】！不开此开关，拔掉数据线后 Shizuku 会立即停止运行。",
                            "1. Open \"About Phone\" and tap \"Build number\" 7 times to unlock Developer Options.\n" +
                                "2. Go to \"Developer Options\" and turn on \"USB debugging\".\n" +
                                "3. ⚠️ Essential keep-alive toggle: Enable \"Allow ADB debugging in charging only mode\"! Without it, Shizuku stops the moment you unplug USB.",
                            "1. 若尚未開啟開發者選項，請先進入「關於手機」連續點擊「版本號碼」7 次。\n" +
                                "2. 進入「開發人員選項」，開啟【USB 偵錯】。\n" +
                                "3. ⚠️ 必開防斷線開關：開啟【「僅充電」模式下允許 ADB 偵錯】！未開啟此開關，拔除傳輸線後 Shizuku 會立即停止執行。"
                        ),
                        isDone = devEnabled,
                        badgeText = devBadge,
                        actionLabel = devActionHonorHuawei,
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "关闭应用启动「自动管理」防止后台被杀",
                            "Disable Auto-Manage in App Launch",
                            "關閉應用程式啟動「自動管理」防止背景被殺"
                        ),
                        description = context.tr(
                            "进入「设置 → 应用 → 应用启动管理」：\n" +
                                "• 找到 Shizuku 与 通话录屏助手；\n" +
                                "• ⚠️ 不要点文字，直接点击右侧蓝色总开关将其关闭；\n" +
                                "• 底部自动弹出三个开关（允许自启动 / 允许关联启动 / 允许后台活动），保持全开点确定即可。",
                            "Go to \"Settings → Apps → App launch\":\n" +
                                "• Find Shizuku and CallScreenRecorder;\n" +
                                "• ⚠️ Toggle OFF the main \"Manage automatically\" switch on the right;\n" +
                                "• In the popup, keep all three switches ON (Auto-launch / Secondary launch / Run in background) and tap OK.",
                            "進入「設定 → 應用程式 → 應用程式啟動管理」：\n" +
                                "• 找到 Shizuku 與 通話錄屏助手；\n" +
                                "• ⚠️ 不要點文字，直接點擊右側藍色總開關將其關閉；\n" +
                                "• 底部自動彈出三個開關（允許自動啟動 / 允許關聯啟動 / 允許背景活動），保持全開後點確定即可。"
                        ),
                        actionLabel = context.tr("直达应用启动管理", "App Launch Settings", "前往應用程式啟動管理"),
                        actionType = GuideActionType.OPEN_STARTUP_MANAGER
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = if (isLegacyMagic) {
                            context.tr(
                                "启动 Shizuku 服务（MagicUI 6.x 专属方式）",
                                "Start Shizuku Service (MagicUI 6.x Guide)",
                                "啟動 Shizuku 服務（MagicUI 6.x 專屬方式）"
                            )
                        } else {
                            context.tr("启动 Shizuku 服务", "Start Shizuku Service", "啟動 Shizuku 服務")
                        },
                        description = if (isLegacyMagic) {
                            context.tr(
                                "荣耀 MagicUI 6.x 隐藏了原生无线调试入口，且直接插线启动后拔线容易被系统终止。最省事防掉线方式：\n" +
                                    "• 方式 A（推荐 · 绿色一键包）：让手机与电脑连同一 Wi-Fi，USB 选「仅充电」，解压并双击 Release 里的「一键安装激活包」→ 按提示先拔线再无线启动；\n" +
                                    "• 拔线掉线秒救技巧：只要已用脚本开启过 5555 无线端口，哪怕拔线瞬间 Shizuku 停了，也无需再连电脑！直接打开 Shizuku App，界面会出现内置的「5555 端口启动」选项，在手机上点一下即可一键原地拉起（重启前一直有效）；\n" +
                                    "• 方式 B（免电脑）：用另一台安卓手机装「甲壳虫 ADB 助手」，两机连线 3 秒激活。",
                                "HONOR MagicUI 6.x hides native Wireless Debugging, and USB-started Shizuku often stops when unplugged. Best drop-proof setup:\n" +
                                    "• Option A (Recommended · One-Click PC Pack): Connect phone and PC to the same Wi-Fi, set USB to \"Charge only\", unzip & run the \"One-Click Activator\" from Releases, then follow the prompt to unplug and start wirelessly.\n" +
                                    "• Instant 5555 One-Tap Relaunch: Once port 5555 has been opened by the script, if Shizuku ever stops after unplugging, you do NOT need a PC again! Open Shizuku and tap its built-in \"Port 5555\" start option right on your phone to relaunch in one tap (stays active until reboot).\n" +
                                    "• Option B (PC-Free): Use a second Android phone with \"Bugjaeger / ADB OTG\" over a USB cable to activate in 3 seconds.",
                                "榮耀 MagicUI 6.x 隱藏了原生無線偵錯入口，且直接插線啟動後拔線容易被系統終止。最省事防斷線方式：\n" +
                                    "• 方式 A（推薦 · 綠色一鍵包）：讓手機與電腦連上同一 Wi-Fi，USB 選「僅充電」，解壓並執行 Release 中的「一鍵安裝啟用包」→ 依提示先拔線再無線啟動；\n" +
                                    "• 拔線斷線秒救技巧：只要已透過腳本開啟過 5555 無線連接埠，哪怕拔線瞬間 Shizuku 停了，也無須再連電腦！直接開啟 Shizuku App，畫面會出現內建的「5555 連接埠啟動」選項，在手機上點一下即可一鍵原地拉起（重新開機前皆有效）；\n" +
                                    "• 方式 B（免電腦）：用另一台 Android 手機安裝「甲殼蟲 ADB 助手」，兩機連線 3 秒啟用。"
                            )
                        } else {
                            context.tr(
                                "• 若开发人员选项中有【无线调试】：打开无线调试 → 使用配对码配对设备 → 在 Shizuku 通知栏填入 6 位配对码即可免电脑启动；\n" +
                                    "• 若找不到无线调试入口：用 Release 里的「一键安装激活包」通过 5555 端口脱线启动；若拔线后停止，直接打开 Shizuku 点击界面里出现的「5555」启动选项即可原地拉起，无需重连电脑（重启前有效）。",
                                "• If Developer Options includes \"Wireless debugging\": turn it on → \"Pair device with pairing code\" → enter the 6-digit code in the Shizuku notification to start without a PC.\n" +
                                    "• If Wireless Debugging is hidden: run the \"One-Click Activator\" from Releases to enable port 5555 and unplug. If Shizuku stops after unplugging, simply open Shizuku and tap the \"5555\" start option on-device for a one-tap relaunch—no PC needed (valid until reboot).",
                                "• 若開發人員選項中有【無線偵錯】：開啟無線偵錯 → 使用配對碼配對裝置 → 在 Shizuku 通知列填入 6 位配對碼即可免電腦啟動；\n" +
                                    "• 若找不到無線偵錯入口：使用 Release 中的「一鍵安裝啟用包」透過 5555 連接埠脫線啟動；若拔線後停止，直接開啟 Shizuku 點擊畫面出現的「5555」啟動選項即可原地拉起，無須重連電腦（重新開機前有效）。"
                            )
                        },
                        isDone = shizukuRunning,
                        badgeText = shizukuRunBadge,
                        actionLabel = openShizukuLabel,
                        actionType = GuideActionType.OPEN_SHIZUKU
                    )
                )
            }

            "huawei" -> {
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "开启华为开发者选项与「仅充电模式 ADB」",
                            "Enable Developer Options & Charge-Only ADB",
                            "開啟華為開發者選項與「僅充電模式 ADB」"
                        ),
                        description = context.tr(
                            "1. 在「关于手机」连续点击【版本号】7 次开启开发者模式。\n" +
                                "2. 在「开发人员选项」中打开【USB 调试】和【“仅充电”模式下允许 ADB 调试】（⚠️ 拔线防 Shizuku 停止必开）。",
                            "1. Go to \"About Phone\" and tap \"Build number\" 7 times to enable Developer Options.\n" +
                                "2. In \"Developer Options\", turn on \"USB debugging\" and \"Allow ADB debugging in charging only mode\" (⚠️ required so Shizuku stays alive after unplugging).",
                            "1. 在「關於手機」連續點擊【版本號碼】7 次開啟開發者模式。\n" +
                                "2. 在「開發人員選項」中開啟【USB 偵錯】與【「僅充電」模式下允許 ADB 偵錯】（⚠️ 拔線防 Shizuku 停止必開）。"
                        ),
                        isDone = devEnabled,
                        badgeText = devBadge,
                        actionLabel = devActionHonorHuawei,
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "配置应用启动管理（防杀后台）",
                            "Configure App Launch (Keep Alive)",
                            "設定應用程式啟動管理（防殺背景）"
                        ),
                        description = context.tr(
                            "在「应用启动管理」中找到 Shizuku 和 通话录屏助手，点击右侧蓝色总开关将其关闭，并在底部弹窗中保持「允许自启动 / 关联启动 / 后台活动」全部开启。",
                            "In \"App launch\", locate Shizuku and CallScreenRecorder, toggle OFF \"Manage automatically\", and keep Auto-launch, Secondary launch, and Run in background all enabled.",
                            "在「應用程式啟動管理」中找到 Shizuku 與 通話錄屏助手，點擊右側藍色總開關將其關閉，並在底部彈窗中保持「允許自動啟動 / 關聯啟動 / 背景活動」全部開啟。"
                        ),
                        actionLabel = context.tr("直达应用启动管理", "App Launch Settings", "前往應用程式啟動管理"),
                        actionType = GuideActionType.OPEN_STARTUP_MANAGER
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr("启动 Shizuku 服务", "Start Shizuku Service", "啟動 Shizuku 服務"),
                        description = context.tr(
                            "若系统版本有【无线调试】可直接配对激活；若无入口，连接电脑运行一次一键激活脚本（开启 5555 端口），拔线后若发现 Shizuku 停止，无需重连电脑——直接打开 Shizuku 点击界面里的「5555」启动选项即可一键原地拉起（手机重启前均有效）。\n" +
                                "注：底层为 Android 10 的早期老机型（如 P20）因系统权限限制不支持方案 B。",
                            "If your OS includes \"Wireless debugging\", pair and start directly. Otherwise, connect to a PC once and run the One-Click Activator (opens port 5555). If Shizuku stops after unplugging, no PC is needed—just open Shizuku and tap the \"5555\" start option for a one-tap relaunch (valid until reboot).\n" +
                                "Note: Legacy Android 10 models (e.g., P20) cannot use Plan B due to OS audio permission limits.",
                            "若系統版本有【無線偵錯】可直接配對啟用；若無入口，連接電腦執行一次一鍵啟用腳本（開啟 5555 連接埠），拔線後若發現 Shizuku 停止，無須重連電腦——直接開啟 Shizuku 點擊畫面中的「5555」啟動選項即可一鍵原地拉起（手機重新開機前皆有效）。\n" +
                                "註：底層為 Android 10 的早期舊機型（如 P20）因系統權限限制不支援方案 B。"
                        ),
                        isDone = shizukuRunning,
                        badgeText = shizukuRunBadge,
                        actionLabel = openShizukuLabel,
                        actionType = GuideActionType.OPEN_SHIZUKU
                    )
                )
            }

            "xiaomi" -> {
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "开启小米开发者选项与无线调试（免电脑）",
                            "Enable Developer Options & Wireless Debugging",
                            "開啟小米開發者選項與無線偵錯（免電腦）"
                        ),
                        description = context.tr(
                            "1. 在「我的设备 → 全部参数与信息」连续点击【OS 版本 / MIUI 版本】7 次。\n" +
                                "2. 在「更多设置 → 开发者选项」打开【USB 调试】和【无线调试】（若遇到权限拦截，顺手打开底部的【USB 调试（安全设置）】）。",
                            "1. Go to \"My device → Detailed info and specs\" and tap \"OS version / MIUI version\" 7 times.\n" +
                                "2. Go to \"Additional settings → Developer options\" and turn on \"USB debugging\" and \"Wireless debugging\" (if permissions are blocked, also enable \"USB debugging (Security settings)\").",
                            "1. 在「我的裝置 → 全部參數與資訊」連續點擊【OS 版本 / MIUI 版本】7 次。\n" +
                                "2. 在「更多設定 → 開發者選項」開啟【USB 偵錯】與【無線偵錯】（若遇到權限攔截，請一併開啟底部的【USB 偵錯（安全設定）】）。"
                        ),
                        isDone = devEnabled,
                        badgeText = devBadge,
                        actionLabel = devActionGeneric,
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "无线配对启动 Shizuku（全程免电脑）",
                            "Start Shizuku via Wireless Pairing (No PC)",
                            "無線配對啟動 Shizuku（全程免電腦）"
                        ),
                        description = context.tr(
                            "打开 Shizuku → 点「配对」→ 切到开发者选项的「无线调试 → 使用配对码配对设备」→ 下拉通知栏填入 6 位配对码 → 返回 Shizuku 点「启动」。",
                            "Open Shizuku → tap \"Pairing\" → go to Developer Options → \"Wireless debugging → Pair device with pairing code\" → enter the 6-digit code in the notification → return to Shizuku and tap \"Start\".",
                            "開啟 Shizuku → 點「配對」→ 切到開發者選項的「無線偵錯 → 使用配對碼配對裝置」→ 下拉通知列填入 6 位配對碼 → 返回 Shizuku 點「啟動」。"
                        ),
                        isDone = shizukuRunning,
                        badgeText = shizukuRunBadge,
                        actionLabel = openShizukuLabel,
                        actionType = GuideActionType.OPEN_SHIZUKU
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "（可选）小米专属：直接免 Shizuku 用方案 A",
                            "(Optional) Xiaomi Bonus: Plan A Without Shizuku",
                            "（可選）小米專屬：直接免 Shizuku 用方案 A"
                        ),
                        description = context.tr(
                            "小米/红米国行自带「微信应用通话录音」！打开系统【录音机 → 右上角设置 → 应用通话录音】勾选微信并开启自动录音，再给本 App 授予文件访问权限，即可零 Shizuku 戴蓝牙耳机无损合成！",
                            "Xiaomi/Redmi (CN ROM) includes built-in WeChat call recording! Open the system Recorder → Settings → App call recording, enable WeChat auto-record, then grant folder access here to auto-mux lossless Bluetooth audio without Shizuku.",
                            "小米/紅米內建「微信應用通話錄音」！開啟系統【錄音機 → 右上角設定 → 應用通話錄音】勾選微信並開啟自動錄音，再授予本 App 檔案存取權限，即可免 Shizuku 戴藍牙耳機無損合成！"
                        ),
                        isDone = allFilesGranted,
                        badgeText = if (allFilesGranted) {
                            context.tr("已授文件权限", "Access Granted", "已授檔案權限")
                        } else {
                            context.tr("可选增强", "Optional", "可選增強")
                        },
                        actionLabel = context.tr("授权访问录音目录", "Grant Folder Access", "授權存取錄音資料夾"),
                        actionType = GuideActionType.OPEN_ALL_FILES_PERMISSION
                    )
                )
            }

            "oppo" -> {
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "开启 ColorOS 无线调试与「禁止权限监控」",
                            "Enable Wireless Debugging & Disable Permission Monitoring",
                            "開啟 ColorOS 無線偵錯與「停用權限監控」"
                        ),
                        description = context.tr(
                            "1. 在「关于本机 → 版本信息」连续点击【版本号】7 次。\n" +
                                "2. 进入「其他设置 → 开发者选项」，打开【无线调试】。\n" +
                                "3. ⚠️ ColorOS 关键开关：滑到开发者选项最底部，务必打开【禁止权限监控】，否则 Shizuku 调用可能失效！",
                            "1. Go to \"About device → Version\" and tap \"Build number\" 7 times.\n" +
                                "2. Go to \"Additional settings → Developer options\" and enable \"Wireless debugging\".\n" +
                                "3. ⚠️ Crucial ColorOS toggle: Scroll to the very bottom of Developer Options and turn ON \"Disable permission monitoring\", or Shizuku commands may fail!",
                            "1. 在「關於本機 → 版本資訊」連續點擊【版本號碼】7 次。\n" +
                                "2. 進入「其他設定 → 開發者選項」，開啟【無線偵錯】。\n" +
                                "3. ⚠️ ColorOS 關鍵開關：滑到開發者選項最底部，務必開啟【停用權限監控】，否則 Shizuku 呼叫可能失效！"
                        ),
                        isDone = devEnabled,
                        badgeText = devBadge,
                        actionLabel = devActionGeneric,
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "无线配对启动 Shizuku（免电脑）",
                            "Start Shizuku via Wireless Pairing (No PC)",
                            "無線配對啟動 Shizuku（免電腦）"
                        ),
                        description = context.tr(
                            "打开 Shizuku 点「配对」，在无线调试中选择「使用配对码配对设备」，通知栏输入 6 位配对码后回到 Shizuku 点「启动」。",
                            "Open Shizuku → tap \"Pairing\" → choose \"Pair device with pairing code\" under Wireless debugging → enter the 6-digit code in the notification → return to Shizuku and tap \"Start\".",
                            "開啟 Shizuku 點「配對」，在無線偵錯中選擇「使用配對碼配對裝置」，於通知列輸入 6 位配對碼後回到 Shizuku 點「啟動」。"
                        ),
                        isDone = shizukuRunning,
                        badgeText = shizukuRunBadge,
                        actionLabel = openShizukuLabel,
                        actionType = GuideActionType.OPEN_SHIZUKU
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "允许后台完全运行（防自动监听中断）",
                            "Allow Full Background Activity",
                            "允許背景完全執行（防自動監聽中斷）"
                        ),
                        description = context.tr(
                            "在「通话录屏助手」应用详情 → 耗电管理中，开启【允许完全后台行为】与【允许应用自启动】。",
                            "In CallScreenRecorder's App Info → Battery usage, enable \"Allow background activity\" and \"Allow auto-launch\" so call monitoring never drops.",
                            "在「通話錄屏助手」應用程式詳情 → 耗電管理中，開啟【允許完全背景行為】與【允許應用自動啟動】。"
                        ),
                        actionLabel = context.tr("直达本 App 详情", "Open App Info", "前往本 App 詳情"),
                        actionType = GuideActionType.OPEN_SELF_APP_INFO
                    )
                )
            }

            "vivo" -> {
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "开启 OriginOS 无线调试（免电脑）",
                            "Enable OriginOS Wireless Debugging (No PC)",
                            "開啟 OriginOS 無線偵錯（免電腦）"
                        ),
                        description = context.tr(
                            "1. 进入「系统管理 → 关于手机 → 版本信息」，连续点击【软件版本号】7 次。\n" +
                                "2. 进入「开发者选项」打开【无线调试】。",
                            "1. Go to \"System management → About phone → Version information\" and tap \"Software version\" 7 times.\n" +
                                "2. Go to \"Developer options\" and enable \"Wireless debugging\".",
                            "1. 進入「系統管理 → 關於手機 → 版本資訊」，連續點擊【軟體版本號碼】7 次。\n" +
                                "2. 進入「開發者選項」開啟【無線偵錯】。"
                        ),
                        isDone = devEnabled,
                        badgeText = devBadge,
                        actionLabel = devActionGeneric,
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "无线配对启动 Shizuku",
                            "Start Shizuku via Wireless Pairing",
                            "無線配對啟動 Shizuku"
                        ),
                        description = context.tr(
                            "打开 Shizuku 点「配对」→ 在无线调试中点「使用配对码配对设备」→ 通知栏输入 6 位配对码 → 返回 Shizuku 点「启动」。",
                            "Open Shizuku → tap \"Pairing\" → in Wireless debugging tap \"Pair device with pairing code\" → enter the 6-digit code in the notification → return to Shizuku and tap \"Start\".",
                            "開啟 Shizuku 點「配對」→ 在無線偵錯中點「使用配對碼配對裝置」→ 通知列輸入 6 位配對碼 → 返回 Shizuku 點「啟動」。"
                        ),
                        isDone = shizukuRunning,
                        badgeText = shizukuRunBadge,
                        actionLabel = openShizukuLabel,
                        actionType = GuideActionType.OPEN_SHIZUKU
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "允许后台高耗电（防杀后台）",
                            "Allow High Background Power Usage",
                            "允許背景高耗電（防殺背景）"
                        ),
                        description = context.tr(
                            "进入「设置 → 电池 → 后台耗电管理」，将「通话录屏助手」设为【允许后台高耗电】。",
                            "Go to \"Settings → Battery → Background power consumption management\" and set CallScreenRecorder to \"Allow high background power usage\".",
                            "進入「設定 → 電池 → 背景耗電管理」，將「通話錄屏助手」設為【允許背景高耗電】。"
                        ),
                        actionLabel = context.tr("直达本 App 详情", "Open App Info", "前往本 App 詳情"),
                        actionType = GuideActionType.OPEN_SELF_APP_INFO
                    )
                )
            }

            else -> {
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "开启开发者选项与无线调试（免电脑）",
                            "Enable Developer Options & Wireless Debugging",
                            "開啟開發者選項與無線偵錯（免電腦）"
                        ),
                        description = context.tr(
                            "1. 进入「设置 → 关于手机」，连续点击【版本号】7 次。\n" +
                                "2. 进入「系统 → 开发者选项」，打开【无线调试】。",
                            "1. Go to \"Settings → About phone\" and tap \"Build number\" 7 times.\n" +
                                "2. Go to \"System → Developer options\" and turn on \"Wireless debugging\".",
                            "1. 進入「設定 → 關於手機」，連續點擊【版本號碼】7 次。\n" +
                                "2. 進入「系統 → 開發者選項」，開啟【無線偵錯】。"
                        ),
                        isDone = devEnabled,
                        badgeText = devBadge,
                        actionLabel = devActionGeneric,
                        actionType = if (devEnabled) GuideActionType.OPEN_DEV_OPTIONS else GuideActionType.OPEN_ABOUT_PHONE
                    )
                )
                steps.add(
                    GuideStep(
                        number = seq++,
                        title = context.tr(
                            "无线配对启动 Shizuku",
                            "Start Shizuku via Wireless Pairing",
                            "無線配對啟動 Shizuku"
                        ),
                        description = context.tr(
                            "打开 Shizuku 点「配对」，进入无线调试点「使用配对码配对设备」，在通知栏填入 6 位配对码后回到 Shizuku 点「启动」。",
                            "Open Shizuku → tap \"Pairing\" → under Wireless debugging tap \"Pair device with pairing code\" → enter the 6-digit code in the notification → return to Shizuku and tap \"Start\".",
                            "開啟 Shizuku 點「配對」，進入無線偵錯點「使用配對碼配對裝置」，於通知列填入 6 位配對碼後回到 Shizuku 點「啟動」。"
                        ),
                        isDone = shizukuRunning,
                        badgeText = shizukuRunBadge,
                        actionLabel = openShizukuLabel,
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
                title = context.tr(
                    "授权「通话录屏助手」使用 Shizuku",
                    "Authorize CallScreenRecorder in Shizuku",
                    "授權「通話錄屏助手」使用 Shizuku"
                ),
                description = context.tr(
                    "Shizuku 启动成功后，点击右侧按钮并选择「始终允许」，即可启用方案 B 微信实时带声录屏与回溯录制。",
                    "Once Shizuku is running, tap the button below and select \"Allow all the time\" to unlock Plan B real-time call recording and Instant Replay.",
                    "Shizuku 啟動成功後，點擊下方按鈕並選擇「始終允許」，即可啟用方案 B 微信即時帶聲錄屏與回溯錄製。"
                ),
                isDone = shizukuReady,
                badgeText = if (shizukuReady) {
                    context.tr("已授权", "Authorized", "已授權")
                } else {
                    context.tr("待授权", "Pending", "待授權")
                },
                actionLabel = if (shizukuReady) {
                    context.tr("已完成", "Done", "已完成")
                } else {
                    context.tr("一键授权 Shizuku", "Authorize Shizuku", "一鍵授權 Shizuku")
                },
                actionType = if (shizukuReady) GuideActionType.NONE else GuideActionType.AUTH_SHIZUKU
            )
        )

        steps.add(
            GuideStep(
                number = seq++,
                title = context.tr(
                    "开启悬浮窗权限（回溯录制强烈推荐）",
                    "Enable Floating Overlay (Recommended for Replay)",
                    "開啟懸浮窗權限（回溯錄製強烈推薦）"
                ),
                description = context.tr(
                    "开启「显示在其他应用上层」后，微信聊天时桌面会出现可拖动小悬浮球，随时一键点「保存」锁定前 N 分钟回溯视频，挂断未点保存也会弹出确认框防遗漏。",
                    "Enabling \"Display over other apps\" shows a draggable floating pill during calls. Tap Save anytime to lock the past N minutes of replay video—and if you hang up without saving, a prompt asks whether to keep it.",
                    "開啟「顯示在其他應用程式上層」後，微信通話時畫面會出現可拖曳小懸浮球，隨時一鍵點「儲存」鎖定前 N 分鐘回溯影片，掛斷未點儲存也會彈出確認框防遺漏。"
                ),
                isDone = overlayGranted,
                badgeText = if (overlayGranted) {
                    context.tr("已开启", "Enabled", "已開啟")
                } else {
                    context.tr("推荐开启", "Recommended", "推薦開啟")
                },
                actionLabel = if (overlayGranted) {
                    context.tr("已开启", "Enabled", "已開啟")
                } else {
                    context.tr("直达悬浮窗设置", "Overlay Settings", "前往懸浮窗設定")
                },
                actionType = if (overlayGranted) GuideActionType.NONE else GuideActionType.OPEN_OVERLAY_PERMISSION
            )
        )

        val brandDisplay = brandDisplayName(context, brandKey)
        val recommendedSummary = if (isCurrentDevice) {
            val planHint = if (planACompat.level == PlanACompatLevel.SUPPORTED_WECHAT) {
                context.tr(
                    "本机同时适合方案 B（实时双录 + 回溯）与方案 A（系统微信录音合成）",
                    "Supports both Plan B (Real-Time + Replay) and Plan A (System Audio Mux).",
                    "本機同時適合方案 B（即時雙錄 + 回溯）與方案 A（系統微信錄音合成）"
                )
            } else {
                context.tr(
                    "本机不支持微信系统通话录音，推荐直接使用【方案 B · Shizuku 实时双录】",
                    "OEM VoIP call recording is unavailable. Plan B (Shizuku Real-Time) is recommended.",
                    "本機不支援微信系統通話錄音，推薦直接使用【方案 B · Shizuku 即時雙錄】"
                )
            }
            context.tr(
                "已自动识别本机：${Build.MANUFACTURER} ${Build.MODEL}（Android ${Build.VERSION.RELEASE} / API $api）\n$planHint",
                "Detected device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / API $api)\n$planHint",
                "已自動識別本機：${Build.MANUFACTURER} ${Build.MODEL}（Android ${Build.VERSION.RELEASE} / API $api）\n$planHint"
            )
        } else {
            context.tr(
                "当前正在浏览「$brandDisplay」的参考配置步骤（非本机品牌）",
                "Viewing reference setup guide for $brandDisplay (not your current device).",
                "目前正在瀏覽「$brandDisplay」的參考設定步驟（非本機品牌）"
            )
        }

        val highlightTip = when (brandKey) {
            "honor", "huawei" -> context.tr(
                "核心避坑：务必打开「“仅充电”模式下允许 ADB 调试」并关闭应用启动管理总开关；若已开 5555 端口后拔线停运，直接在 Shizuku 内点「5555」按钮即可免电脑一键拉起（重启前有效）。",
                "Key Tip: Turn ON \"Allow ADB debugging in charging only mode\" and turn OFF App Launch auto-manage. If Shizuku stops after unplugging with port 5555 enabled, just open Shizuku and tap \"5555\" to relaunch in one tap—no PC needed (until reboot).",
                "核心避坑：務必開啟「『僅充電』模式下允許 ADB 偵錯」並關閉應用程式啟動管理總開關；若已開 5555 連接埠後拔線停運，直接在 Shizuku 內點「5555」按鈕即可免電腦一鍵拉起（重新開機前有效）。"
            )
            "xiaomi" -> context.tr(
                "贴心提示：小米国行既可免电脑无线调试用方案 B，也能在系统录音机里开微信录音直接用方案 A。",
                "Pro Tip: Xiaomi supports both PC-free Wireless Debugging (Plan B) and built-in system Recorder WeChat audio muxing (Plan A).",
                "貼心提示：小米機型既可免電腦無線偵錯用方案 B，也能在系統錄音機裡開啟微信錄音直接使用方案 A。"
            )
            "oppo" -> context.tr(
                "核心避坑：ColorOS 务必在开发者选项最底部开启「禁止权限监控」。",
                "Key Tip: On ColorOS, make sure to enable \"Disable permission monitoring\" at the very bottom of Developer Options.",
                "核心避坑：ColorOS 務必在開發者選項最底部開啟「停用權限監控」。"
            )
            "vivo" -> context.tr(
                "贴心提示：建议在电池管理中将本 App 设为「允许后台高耗电」，保证通话监听不断线。",
                "Pro Tip: Allow \"High background power usage\" in Battery settings so call monitoring stays reliably active.",
                "貼心提示：建議在電池管理中將本 App 設為「允許背景高耗電」，確保通話監聽不斷線。"
            )
            else -> context.tr(
                "贴心提示：Android 11+ 原生无线调试全程免电脑，配对一次即可使用。",
                "Pro Tip: Android 11+ Wireless Debugging works completely PC-free—pair once and you're ready to record.",
                "貼心提示：Android 11+ 原生無線偵錯全程免電腦，配對一次即可使用。"
            )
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
