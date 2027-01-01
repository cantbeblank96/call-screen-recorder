package com.callrecorder.screen

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.callrecorder.screen.databinding.ActivityMainBinding
import com.callrecorder.screen.i18n.LanguageManager
import com.callrecorder.screen.i18n.tr
import com.callrecorder.screen.mux.CallRecordingScanner
import com.callrecorder.screen.mux.MediaProcessService
import com.callrecorder.screen.mux.PlanACoordinator
import com.callrecorder.screen.recorder.AppSettings
import com.callrecorder.screen.recorder.PendingRecordingSession
import com.callrecorder.screen.recorder.PendingSessionKind
import com.callrecorder.screen.recorder.PendingSessionStore
import com.callrecorder.screen.recorder.RecordMode
import com.callrecorder.screen.recorder.RecorderStateHolder
import com.callrecorder.screen.recorder.ScreenCaptureService
import com.callrecorder.screen.recorder.TriggerMode
import com.callrecorder.screen.shizuku.ShizukuInstaller
import com.callrecorder.screen.shizuku.ShizukuManager
import com.callrecorder.screen.shizuku.ShizukuSetupStage
import com.callrecorder.screen.sponsor.SponsorManager
import com.callrecorder.screen.sponsor.SponsorSplashDialog
import com.callrecorder.screen.ui.LibraryFragment
import com.callrecorder.screen.ui.MeFragment
import com.callrecorder.screen.ui.RecordFragment
import com.callrecorder.screen.ui.SettingsFragment
import com.callrecorder.screen.ui.SystemBarInsets
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private lateinit var recordFragment: RecordFragment
    private lateinit var libraryFragment: LibraryFragment
    private lateinit var meFragment: MeFragment
    private lateinit var settingsFragment: SettingsFragment
    private lateinit var activeFragment: Fragment
    private var activeTabId: Int = R.id.nav_record

    companion object {
        private const val KEY_ACTIVE_TAB_ID = "key_active_tab_id"
    }

    private var pendingProjectionAction: String = ScreenCaptureService.ACTION_START_MANUAL
    private var pendingTriggerMode: TriggerMode = TriggerMode.MANUAL
    private var lastHandledNoMatchEventId: Long = 0L
    private var lastLoadedOutputUri: String? = null
    private val promptedSessionIds = mutableSetOf<String>()

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        runOnUiThread {
            notifyShizukuChanged()
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                toast(tr("Shizuku 授权成功，可以使用方案 B 与微信自动录屏了", "Shizuku authorized. Plan B and auto call recording are ready.", "Shizuku 授權成功，可以使用方案 B 與微信自動錄影了"))
            }
        }
    }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { notifyShizukuChanged() }
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { notifyShizukuChanged() }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val intent = Intent(this, ScreenCaptureService::class.java).apply {
                action = pendingProjectionAction
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
                putExtra(ScreenCaptureService.EXTRA_TRIGGER_MODE, pendingTriggerMode.name)
            }
            ContextCompat.startForegroundService(this, intent)
        } else {
            toast(tr("未授权录屏权限", "Screen recording permission denied", "未授權錄影權限"))
        }
    }

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        launchScreenCaptureConsent()
    }

    private val storagePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (settingsFragment.isAdded) settingsFragment.refreshAllUi()
        if (libraryFragment.isAdded) libraryFragment.loadVideos()
    }

    private val manualAudioPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            showManualOffsetDialog(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        LanguageManager.applySavedLanguage(this)
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBarInsets.apply(binding.fragmentContainer, binding.bottomNav)

        setupNavigation(savedInstanceState)
        observeGlobalEvents()

        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
        Shizuku.addBinderDeadListener(shizukuBinderDeadListener)

        if (savedInstanceState == null) {
            scanPendingOrRecoveredSessions()
            maybeShowMonthlySponsorSplash()
            if (!maybeShowFirstInstallDemoPrompt()) {
                checkLowStorageAndPrompt(forceShow = false)
            }
        }
    }

    private fun scanPendingOrRecoveredSessions() {
        lifecycleScope.launch(Dispatchers.IO) {
            val st = RecorderStateHolder.state.value
            if (st.isRecording || st.isMuxing) return@launch
            val sessions = PendingSessionStore.discoverCrashSessionsAndSweepDebris(
                context = applicationContext,
                isMediaProcessing = MediaProcessService.isActiveNow()
            )
            if (sessions.isNotEmpty()) {
                RecorderStateHolder.update { it.copy(pendingSessions = sessions) }
            }
        }
    }

    private fun maybeShowFirstInstallDemoPrompt(): Boolean {
        if (AppSettings.hasShownFirstInstallDemoPrompt(this)) return false
        AppSettings.markFirstInstallDemoPromptShown(this)
        MaterialAlertDialogBuilder(this)
            .setTitle(tr("欢迎使用通话录屏助手", "Welcome to Call Screen Recorder", "歡迎使用通話錄影助手"))
            .setMessage(
                tr(
                    "首次使用，是否进入「演示模式」快速了解回溯录制与录像库功能？\n\n后续可随时在「我的 → 演示模式」重新查看。",
                    "First time here? Try Demo Mode for a quick tour of Replay Buffer and the Video Library.\n\nYou can revisit it anytime in Me → Demo Mode.",
                    "首次使用，是否進入「演示模式」快速了解回溯錄製與錄影庫功能？\n\n後續可隨時在「我的 → 演示模式」重新查看。"
                )
            )
            .setPositiveButton(tr("进入演示", "Try Demo", "進入演示")) { _, _ ->
                startActivity(com.callrecorder.screen.ui.DemoTutorialActivity.createIntent(this))
            }
            .setNegativeButton(tr("开始使用", "Get Started", "開始使用")) { _, _ ->
                checkLowStorageAndPrompt(forceShow = false)
            }
            .show()
        return true
    }

    fun switchToLibraryTab() {
        binding.bottomNav.selectedItemId = R.id.nav_library
    }

    private fun checkLowStorageAndPrompt(forceShow: Boolean) {
        val availBytes = AppSettings.getAvailableStorageBytes()
        if (availBytes >= AppSettings.LOW_STORAGE_THRESHOLD_BYTES) return
        if (!forceShow && !AppSettings.shouldShowLowStoragePromptToday(this)) return

        val availGb = availBytes / (1024.0 * 1024.0 * 1024.0)
        val alreadyCompact = AppSettings.isSpaceSavingCallMode(this)
        val advice = if (alreadyCompact) {
            tr(
                "手机剩余空间 %.1f GB，建议前往录像库压缩或清理旧视频。",
                "%.1f GB free storage left. Consider compressing or cleaning up old videos in the Library.",
                "手機剩餘空間 %.1f GB，建議前往錄影庫壓縮或清理舊影片。"
            ).format(availGb)
        } else {
            tr(
                "手机剩余空间 %.1f GB，建议开启「省空间通话模式」或压缩旧视频。",
                "%.1f GB free storage left. Consider enabling Space-Saving Call Mode or compressing old videos.",
                "手機剩餘空間 %.1f GB，建議開啟「省空間通話模式」或壓縮舊影片。"
            ).format(availGb)
        }

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(tr("⚠️ 存储空间不足 (%.1f GB)", "⚠️ Low Storage (%.1f GB)", "⚠️ 儲存空間不足 (%.1f GB)").format(availGb))
            .setMessage(advice)
            .setNegativeButton(tr("暂不", "Later", "暫不")) { _, _ ->
                AppSettings.markLowStoragePromptDismissedToday(this)
            }
            .setNeutralButton(tr("清理录像", "Clean Up", "清理錄影")) { _, _ ->
                AppSettings.markLowStoragePromptDismissedToday(this)
                switchToLibraryTab()
            }

        if (!alreadyCompact) {
            builder.setPositiveButton(tr("开启省空间", "Enable Space-Saving", "開啟省空間")) { _, _ ->
                AppSettings.setSpaceSavingCallMode(this, true)
                AppSettings.markLowStoragePromptDismissedToday(this)
                if (settingsFragment.isAdded) settingsFragment.refreshAllUi()
                toast(tr("已开启省空间模式", "Space-Saving Mode enabled", "已開啟省空間模式"))
            }
        } else {
            builder.setPositiveButton(tr("去录像库", "Open Library", "前往錄影庫")) { _, _ ->
                AppSettings.markLowStoragePromptDismissedToday(this)
                switchToLibraryTab()
            }
        }
        builder.show()
    }

    private fun maybeShowMonthlySponsorSplash() {
        val inGracePeriod = SponsorManager.recordAndCheckGraceLaunch(applicationContext)
        if (SponsorManager.getServerBaseUrl(this).isEmpty()) return

        lifecycleScope.launch(Dispatchers.IO) {
            // If logged in, sync device slot state first so a revoked/transferred device clears its local token immediately
            if (SponsorManager.isLoggedIn(applicationContext)) {
                SponsorManager.fetchMeAndSync(applicationContext)
            }
            // Never interrupt a brand-new user during their first few launches
            if (inGracePeriod) return@launch

            val status = SponsorManager.getSupporterStatus(applicationContext)
            if (status.isSupporter) return@launch

            val remote = SponsorManager.fetchRemoteSponsorConfig(applicationContext) ?: return@launch
            if (!remote.enabled) return@launch
            val viewed = SponsorManager.getMonthlyViewCount(applicationContext)
            if (viewed >= remote.monthlyCap) return@launch
            val nextNum = SponsorManager.recordSponsorView(applicationContext)
            withContext(Dispatchers.Main) {
                if (!isFinishing && !isDestroyed) {
                    SponsorSplashDialog.show(this@MainActivity, remote, nextNum, isPreview = false)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_ACTIVE_TAB_ID, activeTabId)
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
        Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
        super.onDestroy()
    }

    private fun setupNavigation(savedInstanceState: Bundle?) {
        activeTabId = savedInstanceState?.getInt(KEY_ACTIVE_TAB_ID, R.id.nav_record) ?: R.id.nav_record

        if (savedInstanceState == null) {
            recordFragment = RecordFragment()
            libraryFragment = LibraryFragment()
            meFragment = MeFragment()
            settingsFragment = SettingsFragment()

            supportFragmentManager.beginTransaction()
                .add(R.id.fragmentContainer, settingsFragment, "settings").hide(settingsFragment)
                .add(R.id.fragmentContainer, meFragment, "me").hide(meFragment)
                .add(R.id.fragmentContainer, libraryFragment, "library").hide(libraryFragment)
                .add(R.id.fragmentContainer, recordFragment, "record")
                .commit()
            activeFragment = recordFragment
        } else {
            recordFragment = (supportFragmentManager.findFragmentByTag("record") as? RecordFragment) ?: RecordFragment()
            libraryFragment = (supportFragmentManager.findFragmentByTag("library") as? LibraryFragment) ?: LibraryFragment()
            meFragment = (supportFragmentManager.findFragmentByTag("me") as? MeFragment) ?: MeFragment()
            settingsFragment = (supportFragmentManager.findFragmentByTag("settings") as? SettingsFragment) ?: SettingsFragment()

            val tx = supportFragmentManager.beginTransaction()
            if (!recordFragment.isAdded) tx.add(R.id.fragmentContainer, recordFragment, "record")
            if (!libraryFragment.isAdded) tx.add(R.id.fragmentContainer, libraryFragment, "library")
            if (!meFragment.isAdded) tx.add(R.id.fragmentContainer, meFragment, "me")
            if (!settingsFragment.isAdded) tx.add(R.id.fragmentContainer, settingsFragment, "settings")

            activeFragment = when (activeTabId) {
                R.id.nav_library -> libraryFragment
                R.id.nav_me -> meFragment
                R.id.nav_settings -> settingsFragment
                else -> recordFragment
            }
            listOf(recordFragment, libraryFragment, meFragment, settingsFragment).forEach { f ->
                if (f == activeFragment) tx.show(f) else tx.hide(f)
            }
            tx.commit()
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            activeTabId = item.itemId
            val target: Fragment = when (item.itemId) {
                R.id.nav_library -> {
                    if (libraryFragment.isAdded) libraryFragment.loadVideos()
                    libraryFragment
                }
                R.id.nav_me -> {
                    if (meFragment.isAdded) meFragment.refreshUi()
                    meFragment
                }
                R.id.nav_settings -> {
                    if (settingsFragment.isAdded) settingsFragment.refreshAllUi()
                    settingsFragment
                }
                else -> {
                    if (recordFragment.isAdded) recordFragment.refreshHealthBanner()
                    recordFragment
                }
            }
            if (target != activeFragment) {
                supportFragmentManager.beginTransaction()
                    .hide(activeFragment)
                    .show(target)
                    .commit()
                activeFragment = target
            }
            true
        }
        if (binding.bottomNav.selectedItemId != activeTabId) {
            binding.bottomNav.selectedItemId = activeTabId
        }
    }

    private fun observeGlobalEvents() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                RecorderStateHolder.state.collectLatest { state ->
                    if (state.planANoMatchEventId != 0L && state.planANoMatchEventId != lastHandledNoMatchEventId) {
                        lastHandledNoMatchEventId = state.planANoMatchEventId
                        showPlanANoMatchDialog()
                    }
                    val nextPending = state.pendingSessions.firstOrNull { it.sessionId !in promptedSessionIds }
                    if (nextPending != null) {
                        promptedSessionIds.add(nextPending.sessionId)
                        showPendingSessionDialog(nextPending, state.pendingSessions.size)
                    }
                    val outUri = state.lastOutputUri
                    if (!state.isRecording && !state.isMuxing && outUri != null && outUri != lastLoadedOutputUri && libraryFragment.isAdded) {
                        lastLoadedOutputUri = outUri
                        libraryFragment.loadVideos()
                    }
                }
            }
        }
    }

    private fun notifyShizukuChanged() {
        if (recordFragment.isAdded) recordFragment.refreshHealthBanner()
        if (settingsFragment.isAdded) settingsFragment.refreshAllUi()
    }

    fun requestStartManualRecording() {
        if (!ensureAudioEngineReady()) return
        pendingProjectionAction = ScreenCaptureService.ACTION_START_MANUAL
        pendingTriggerMode = TriggerMode.MANUAL
        checkNotificationThenRequestProjection()
    }

    fun requestStartAutoMonitor(triggerMode: TriggerMode) {
        if (!ensureAudioEngineReady()) return
        if (triggerMode == TriggerMode.REPLAY_BUFFER && !Settings.canDrawOverlays(this)) {
            toast(
                tr(
                    "提示：开启悬浮控制球后，通话中点一下悬浮球即可锁定保存回溯视频",
                    "Tip: Enable the floating pill to lock and save replay videos with one tap during calls.",
                    "提示：開啟懸浮控制球後，通話中點一下懸浮球即可鎖定儲存回溯影片"
                )
            )
        }
        pendingProjectionAction = ScreenCaptureService.ACTION_START_MONITOR
        pendingTriggerMode = triggerMode
        checkNotificationThenRequestProjection()
    }

    fun stopActiveRecordingOnly() {
        val intent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_STOP_RECORDING
        }
        startService(intent)
    }

    fun stopAllMonitoring() {
        val intent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_STOP_ALL
        }
        startService(intent)
    }

    private fun ensureAudioEngineReady(): Boolean {
        if (AppSettings.getRecordMode(this) == RecordMode.PLAN_B_SHIZUKU_REALTIME) {
            if (ShizukuInstaller.getStage(this) != ShizukuSetupStage.READY) {
                handleShizukuWizardClick()
                return false
            }
        }
        return true
    }

    private fun checkNotificationThenRequestProjection() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        launchScreenCaptureConsent()
    }

    private fun launchScreenCaptureConsent() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    fun handleShizukuWizardClick() {
        when (ShizukuInstaller.getStage(this)) {
            ShizukuSetupStage.NOT_INSTALLED -> {
                val res = ShizukuInstaller.launchBundledInstaller(this)
                res.onSuccess { launched ->
                    if (!launched) {
                        toast(
                            tr(
                                "请先允许“安装未知应用”，返回后再点一次即可安装 Shizuku",
                                "Please allow \"Install unknown apps\", then return and tap again to install Shizuku.",
                                "請先允許「安裝未知應用程式」，返回後再點一次即可安裝 Shizuku"
                            )
                        )
                    } else {
                        toast(
                            tr(
                                "已拉起内置 Shizuku 安装包，请点击“安装”",
                                "Opened bundled Shizuku installer. Tap Install to continue.",
                                "已開啟內建 Shizuku 安裝檔，請點擊「安裝」"
                            )
                        )
                    }
                }.onFailure { err ->
                    toast(tr("拉起安装失败：${err.message}", "Failed to launch installer: ${err.message}", "開啟安裝失敗：${err.message}"))
                }
            }
            ShizukuSetupStage.INSTALLED_NOT_RUNNING -> showShizukuGuideDialog()
            ShizukuSetupStage.RUNNING_NOT_AUTHORIZED -> ShizukuManager.requestPermission()
            ShizukuSetupStage.READY -> {
                notifyShizukuChanged()
                toast(tr("Shizuku 已就绪（UID ${ShizukuManager.getUid()}）", "Shizuku ready (UID ${ShizukuManager.getUid()})", "Shizuku 已就緒（UID ${ShizukuManager.getUid()}）"))
            }
        }
    }

    private fun showShizukuGuideDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(tr("步骤 2/3：启动 Shizuku 服务", "Step 2/3: Start Shizuku Service", "步驟 2/3：啟動 Shizuku 服務"))
            .setMessage(
                tr(
                    "首次使用需激活 Shizuku 服务（手机不重启就一直有效）：\n\n" +
                        "【⚠️ 华为 / 荣耀手机必看】\n" +
                        "请务必在「开发者选项」中打开「“仅充电”模式下允许 ADB 调试」，并将 Shizuku 的应用启动管理设为手动允许后台活动，否则拔掉 USB 线后 Shizuku 会立即停止！\n\n" +
                        "【方式一：纯手机无线调试（Android 11+ 免电脑）】\n" +
                        "1. 点下方按钮打开 Shizuku → 点“配对”；\n" +
                        "2. 在开发者选项开启“无线调试”并点击“使用配对码配对设备”，在通知栏填入 6 位配对码；\n" +
                        "3. 返回 Shizuku 点“启动”，显示运行中后回到本 App 即可。\n\n" +
                        "【方式二：电脑 USB 一键激活（适合无无线调试入口的机型）】\n" +
                        "打开 USB 调试及“仅充电模式下允许 ADB 调试”连电脑，运行一次激活命令后即可拔线长期使用。",
                    "Activate Shizuku once (stays active until reboot):\n\n" +
                        "[⚠️ Huawei / Honor Users]\n" +
                        "Enable \"Allow ADB debugging in charging only mode\" in Developer Options, and set Shizuku's App Launch to Manual with background activity allowed — otherwise Shizuku stops when unplugging USB!\n\n" +
                        "[Method 1: Wireless Debugging (Android 11+, No PC)]\n" +
                        "1. Tap below to open Shizuku → tap \"Pairing\";\n" +
                        "2. In Developer Options, enable \"Wireless debugging\" → \"Pair device with pairing code\", and enter the 6-digit code in the notification;\n" +
                        "3. Return to Shizuku and tap \"Start\", then come back once it shows running.\n\n" +
                        "[Method 2: PC USB Activation]\n" +
                        "Enable USB debugging (and \"Allow ADB debugging in charging only mode\"), connect to a PC, and run the activation command once.",
                    "首次使用需啟用 Shizuku 服務（手機不重啟就一直有效）：\n\n" +
                        "【⚠️ 華為 / 榮耀手機必看】\n" +
                        "請務必在「開發人員選項」中開啟「『僅充電』模式下允許 ADB 偵錯」，並將 Shizuku 的應用程式啟動管理設為手動允許背景活動，否則拔掉 USB 線後 Shizuku 會立即停止！\n\n" +
                        "【方式一：純手機無線偵錯（Android 11+ 免電腦）】\n" +
                        "1. 點下方按鈕開啟 Shizuku → 點「配對」；\n" +
                        "2. 在開發人員選項開啟「無線偵錯」並點擊「使用配對碼配對裝置」，在通知欄填入 6 位配對碼；\n" +
                        "3. 返回 Shizuku 點「啟動」，顯示執行中後回到本 App 即可。\n\n" +
                        "【方式二：電腦 USB 一鍵啟用（適合無無線偵錯入口的機型）】\n" +
                        "開啟 USB 偵錯及「僅充電模式下允許 ADB 偵錯」連電腦，執行一次啟用指令後即可拔線長期使用。"
                )
            )
            .setPositiveButton(tr("立即打开 Shizuku", "Open Shizuku", "立即開啟 Shizuku")) { _, _ ->
                if (!ShizukuInstaller.openShizukuApp(this)) {
                    toast(tr("未找到 Shizuku，请先点击一键安装", "Shizuku not found. Please install it first.", "未找到 Shizuku，請先點擊一鍵安裝"))
                }
            }
            .setNeutralButton(tr("本机专属向导", "Device Guide", "本機專屬指南")) { _, _ ->
                startActivity(Intent(this, com.callrecorder.screen.guide.DeviceGuideActivity::class.java))
            }
            .setNegativeButton(tr("稍后", "Later", "稍後"), null)
            .show()
    }

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun requestStorageOrAllFilesPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Throwable) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            storagePermLauncher.launch(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            )
        }
    }

    fun launchManualAudioPicker() {
        if (RecorderStateHolder.state.value.pendingRawVideo == null) {
            toast(tr("当前没有待合成的无声录屏", "No silent screen recording pending mux", "目前沒有待合成的無聲錄影"))
            return
        }
        manualAudioPickerLauncher.launch(arrayOf("audio/*"))
    }

    fun showSystemRecordingPickerDialog() {
        val raw = RecorderStateHolder.state.value.pendingRawVideo
        if (raw == null) {
            toast(tr("请先用方案 A 录一段无声视频，再选择音频合成", "Record a silent video with Plan A first, then select audio to mux.", "請先用方案 A 錄一段無聲影片，再選擇音訊合成"))
            return
        }
        if (!hasAllFilesAccess()) {
            toast(tr("请先开启“所有文件访问权限”以读取系统录音目录", "Please grant All Files Access to read system call recordings.", "請先開啟「所有檔案存取權限」以讀取系統錄音目錄"))
            requestStorageOrAllFilesPermission()
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val files = CallRecordingScanner.listRecentRecordings(applicationContext, 20)
            withContext(Dispatchers.Main) {
                if (files.isEmpty()) {
                    toast(
                        tr(
                            "系统录音目录下暂无音频文件，请使用“手动选音频文件”",
                            "No audio files found in system recording folders. Try Pick Audio File instead.",
                            "系統錄音目錄下暫無音訊檔案，請使用「手動選音訊檔案」"
                        )
                    )
                    return@withContext
                }
                val labels = files.map { f ->
                    "${f.name}  (${f.length() / 1024L}KB)"
                }.toTypedArray()
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(tr("选择一条系统录音进行合成", "Select System Call Recording", "選擇一條系統錄音進行合成"))
                    .setItems(labels) { _, which ->
                        val picked = files[which]
                        showManualOffsetDialog(Uri.fromFile(picked), picked.name)
                    }
                    .setNegativeButton(tr("取消", "Cancel", "取消"), null)
                    .show()
            }
        }
    }

    private fun showPendingSessionDialog(session: PendingRecordingSession, totalPendingCount: Int) {
        val timeStr = String.format("%02d:%02d", session.durationSec / 60, session.durationSec % 60)
        val countSuffix = if (totalPendingCount > 1) {
            tr("（共 $totalPendingCount 条待处理）", " ($totalPendingCount pending)", "（共 $totalPendingCount 筆待處理）")
        } else {
            ""
        }
        val title = when (session.kind) {
            PendingSessionKind.REPLAY_REVIEW -> tr("保存回溯录屏？$countSuffix", "Save Replay Recording?$countSuffix", "儲存回溯錄影？$countSuffix")
            PendingSessionKind.SINGLE_SAVE_RETRY, PendingSessionKind.REPLAY_SAVE_RETRY ->
                tr("⚠️ 保存失败，原片已保留$countSuffix", "⚠️ Save Failed — Original Preserved$countSuffix", "⚠️ 儲存失敗，原片已保留$countSuffix")
            PendingSessionKind.CRASH_RECOVERED -> tr("🛟 发现可恢复录像$countSuffix", "🛟 Recoverable Recording Found$countSuffix", "🛟 發現可復原錄影$countSuffix")
        }
        val msg = when (session.kind) {
            PendingSessionKind.REPLAY_REVIEW ->
                tr(
                    "通话已结束，已暂存约 $timeStr 回溯缓存，是否保存到录像库？",
                    "Call ended. About $timeStr of replay buffer is available. Save to Library?",
                    "通話已結束，已暫存約 $timeStr 回溯快取，是否儲存到錄影庫？"
                )
            PendingSessionKind.SINGLE_SAVE_RETRY, PendingSessionKind.REPLAY_SAVE_RETRY ->
                "${session.lastError.ifBlank { tr("写入相册失败，原片已保留。", "Failed to save to gallery. Original preserved.", "寫入相簿失敗，原片已保留。") }}\n" +
                    tr("释放空间后可重试保存。", "Free up storage and retry saving.", "釋放空間後可重試儲存。")
            PendingSessionKind.CRASH_RECOVERED ->
                tr(
                    "检测到上次中断留下的录像片段，是否恢复到录像库？",
                    "Found an interrupted recording from earlier. Recover it to the Library?",
                    "偵測到上次中斷留下的錄影片段，是否復原到錄影庫？"
                )
        }
        val positiveText = if (session.kind == PendingSessionKind.REPLAY_REVIEW) {
            tr("保存", "Save", "儲存")
        } else {
            tr("重试保存", "Retry Save", "重試儲存")
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(msg)
            .setCancelable(false)
            .setPositiveButton(positiveText) { _, _ ->
                startService(Intent(this, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_SAVE_PENDING_REPLAY
                    putExtra(ScreenCaptureService.EXTRA_SESSION_ID, session.sessionId)
                })
            }
            .setNeutralButton(tr("稍后", "Later", "稍後"), null)
            .setNegativeButton(tr("丢弃", "Discard", "捨棄")) { _, _ ->
                startService(Intent(this, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_DISCARD_PENDING_REPLAY
                    putExtra(ScreenCaptureService.EXTRA_SESSION_ID, session.sessionId)
                })
            }
            .show()
    }

    private fun showPlanANoMatchDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(tr("未自动找到本次录屏对应的系统录音", "No Matching System Recording Found", "未自動找到本次錄影對應的系統錄音"))
            .setMessage(
                tr(
                    "已为你保留无声视频，但系统录音目录里未发现与本次录屏时间重叠的新文件。\n\n" +
                        "你也可以直接从本机系统录音列表里挑选一条测试合成：",
                    "Your silent screen video is saved, but no overlapping system call recording was found.\n\n" +
                        "You can also pick one manually from your device's recording list:",
                    "已為您保留無聲影片，但系統錄音目錄裡未發現與本次錄影時間重疊的新檔案。\n\n" +
                        "您也可以直接從本機系統錄音列表裡挑選一條測試合成："
                )
            )
            .setPositiveButton(tr("从本机录音列表选择", "Pick from Recordings", "從本機錄音列表選擇")) { _, _ ->
                showSystemRecordingPickerDialog()
            }
            .setNegativeButton(tr("知道了", "OK", "知道了"), null)
            .show()
    }

    private fun showManualOffsetDialog(audioUri: Uri, overrideName: String? = null) {
        val raw = RecorderStateHolder.state.value.pendingRawVideo ?: return
        val audioName = overrideName ?: queryDisplayName(audioUri) ?: tr("选定音频", "Selected Audio", "選定音訊")
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            hint = "0.0"
            setText("0.0")
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(tr("音画偏移微调（秒）", "Audio Offset Adjustment (sec)", "音畫偏移微調（秒）"))
            .setMessage(
                tr(
                    "已选音频：$audioName\n\n" +
                        "• 填 0：音频与视频同时对齐开始\n" +
                        "• 填正数（如 5.0）：音频比录屏早开始 5 秒，自动裁掉音频前 5 秒\n" +
                        "• 填负数（如 -2.0）：音频比录屏晚开始 2 秒",
                    "Selected audio: $audioName\n\n" +
                        "• 0: Align audio and video at start\n" +
                        "• Positive (e.g. 5.0): Audio started 5s earlier; trims first 5s\n" +
                        "• Negative (e.g. -2.0): Audio started 2s later",
                    "已選音訊：$audioName\n\n" +
                        "• 填 0：音訊與影片同時對齊開始\n" +
                        "• 填正數（如 5.0）：音訊比錄影早開始 5 秒，自動裁掉音訊前 5 秒\n" +
                        "• 填負數（如 -2.0）：音訊比錄影晚開始 2 秒"
                )
            )
            .setView(input)
            .setPositiveButton(tr("开始合成", "Mux Now", "開始合成")) { _, _ ->
                val sec = input.text.toString().toDoubleOrNull() ?: 0.0
                PlanACoordinator.manualMux(applicationContext, raw, audioUri, audioName, (sec * 1000.0).toLong())
            }
            .setNegativeButton(tr("取消", "Cancel", "取消"), null)
            .show()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
