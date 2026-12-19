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
                toast("Shizuku 授权成功，可以使用方案 B 与微信自动录屏了")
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
            toast("未授权录屏权限")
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
            .setTitle("🎓 欢迎使用通话录屏助手")
            .setMessage(
                "首次打开，是否先进入「演示模式」花 1 分钟快速上手？\n\n" +
                    "演示模式提供安全可交互的模拟演练（体验回溯录制、悬浮球防入画、树状录像组、全屏看树画板与后台压缩打码），不会改动手机真实文件。\n\n" +
                    "后续随时可在「我的 → 演示模式与新手教程」重新进入。"
            )
            .setPositiveButton("进入演示模式学习") { _, _ ->
                startActivity(com.callrecorder.screen.ui.DemoTutorialActivity.createIntent(this))
            }
            .setNegativeButton("直接开始使用") { _, _ ->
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
            "你已开启「省空间通话模式」，但当前剩余存储仍仅剩 %.1f GB（不足 10 GB）。\n\n建议前往录像库对已有大文件进行一键压缩瘦身或清理，避免长时间通话录屏中断。".format(availGb)
        } else {
            "检测到手机剩余可用空间仅剩 %.1f GB（不足 10 GB）。\n\n常规高码率录屏 15 分钟约占 0.5 GB，建议：\n• 开启「省空间通话模式」（体积缩减至约 1/3）；\n• 或前往录像库对旧录像一键压缩 / 转为纯语音音频。".format(availGb)
        }

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle("⚠️ 手机存储空间紧张（剩余 %.1f GB）".format(availGb))
            .setMessage(advice)
            .setNegativeButton("暂不处理") { _, _ ->
                AppSettings.markLowStoragePromptDismissedToday(this)
            }
            .setNeutralButton("去录像库压缩整理") { _, _ ->
                AppSettings.markLowStoragePromptDismissedToday(this)
                switchToLibraryTab()
            }

        if (!alreadyCompact) {
            builder.setPositiveButton("开启省空间模式") { _, _ ->
                AppSettings.setSpaceSavingCallMode(this, true)
                AppSettings.markLowStoragePromptDismissedToday(this)
                if (settingsFragment.isAdded) settingsFragment.refreshAllUi()
                toast("已切换为省空间通话模式（720P · 15FPS · 动态低码率）")
            }
        } else {
            builder.setPositiveButton("前往录像库") { _, _ ->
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
            toast("提示：开启悬浮控制球后，通话中点一下悬浮球即可锁定保存回溯视频")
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
                        toast("请先允许“安装未知应用”，返回后再点一次即可安装 Shizuku")
                    } else {
                        toast("已拉起内置 Shizuku 安装包，请点击“安装”")
                    }
                }.onFailure { err ->
                    toast("拉起安装失败：${err.message}")
                }
            }
            ShizukuSetupStage.INSTALLED_NOT_RUNNING -> showShizukuGuideDialog()
            ShizukuSetupStage.RUNNING_NOT_AUTHORIZED -> ShizukuManager.requestPermission()
            ShizukuSetupStage.READY -> {
                notifyShizukuChanged()
                toast("Shizuku 已就绪（UID ${ShizukuManager.getUid()}）")
            }
        }
    }

    private fun showShizukuGuideDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("步骤 2/3：启动 Shizuku 服务")
            .setMessage(
                "首次使用需激活 Shizuku 服务（手机不重启就一直有效）：\n\n" +
                    "【⚠️ 华为 / 荣耀手机必看】\n" +
                    "请务必在「开发者选项」中打开「“仅充电”模式下允许 ADB 调试」，并将 Shizuku 的应用启动管理设为手动允许后台活动，否则拔掉 USB 线后 Shizuku 会立即停止！\n\n" +
                    "【方式一：纯手机无线调试（Android 11+ 免电脑）】\n" +
                    "1. 点下方按钮打开 Shizuku → 点“配对”；\n" +
                    "2. 在开发者选项开启“无线调试”并点击“使用配对码配对设备”，在通知栏填入 6 位配对码；\n" +
                    "3. 返回 Shizuku 点“启动”，显示运行中后回到本 App 即可。\n\n" +
                    "【方式二：电脑 USB 一键激活（适合无无线调试入口的机型）】\n" +
                    "打开 USB 调试及“仅充电模式下允许 ADB 调试”连电脑，运行一次激活命令后即可拔线长期使用。"
            )
            .setPositiveButton("立即打开 Shizuku") { _, _ ->
                if (!ShizukuInstaller.openShizukuApp(this)) {
                    toast("未找到 Shizuku，请先点击一键安装")
                }
            }
            .setNeutralButton("本机专属向导") { _, _ ->
                startActivity(Intent(this, com.callrecorder.screen.guide.DeviceGuideActivity::class.java))
            }
            .setNegativeButton("稍后", null)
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
            toast("当前没有待合成的无声录屏")
            return
        }
        manualAudioPickerLauncher.launch(arrayOf("audio/*"))
    }

    fun showSystemRecordingPickerDialog() {
        val raw = RecorderStateHolder.state.value.pendingRawVideo
        if (raw == null) {
            toast("请先用方案 A 录一段无声视频，再选择音频合成")
            return
        }
        if (!hasAllFilesAccess()) {
            toast("请先开启“所有文件访问权限”以读取系统录音目录")
            requestStorageOrAllFilesPermission()
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val files = CallRecordingScanner.listRecentRecordings(applicationContext, 20)
            withContext(Dispatchers.Main) {
                if (files.isEmpty()) {
                    toast("系统录音目录下暂无音频文件，请使用“手动选音频文件”")
                    return@withContext
                }
                val labels = files.map { f ->
                    "${f.name}  (${f.length() / 1024L}KB)"
                }.toTypedArray()
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("选择一条系统录音进行合成")
                    .setItems(labels) { _, which ->
                        val picked = files[which]
                        showManualOffsetDialog(Uri.fromFile(picked), picked.name)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }

    private fun showPendingSessionDialog(session: PendingRecordingSession, totalPendingCount: Int) {
        val timeStr = String.format("%02d:%02d", session.durationSec / 60, session.durationSec % 60)
        val countSuffix = if (totalPendingCount > 1) "（共 $totalPendingCount 条待处理）" else ""
        val title = when (session.kind) {
            PendingSessionKind.REPLAY_REVIEW -> "通话已结束，是否保存回溯录屏？$countSuffix"
            PendingSessionKind.SINGLE_SAVE_RETRY, PendingSessionKind.REPLAY_SAVE_RETRY -> "⚠️ 录像保存失败（原片已安全保留）$countSuffix"
            PendingSessionKind.CRASH_RECOVERED -> "🛟 发现异常中断留下的可恢复录像$countSuffix"
        }
        val msg = when (session.kind) {
            PendingSessionKind.REPLAY_REVIEW ->
                "刚刚的通话未提前点锁定保存，已为你安全暂存约 $timeStr 的回溯缓存（共 ${session.segmentPaths.size} 段）。\n\n是否立即合并保存到录像库？"
            PendingSessionKind.SINGLE_SAVE_RETRY, PendingSessionKind.REPLAY_SAVE_RETRY ->
                "${session.lastError.ifBlank { "上次写入相册未成功，已安全保留可恢复文件。" }}\n\n你可以释放手机存储空间后点「重试保存」，或选择丢弃。"
            PendingSessionKind.CRASH_RECOVERED ->
                "${session.lastError.ifBlank { "上次录屏进程异常中断，检测到完整的已录制片段。" }}\n\n是否立即合并恢复到录像库？"
        }
        val positiveText = if (session.kind == PendingSessionKind.REPLAY_REVIEW) "保存至录像库" else "立即重试 / 恢复保存"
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
            .setNeutralButton("稍后处理", null)
            .setNegativeButton("确认丢弃") { _, _ ->
                startService(Intent(this, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_DISCARD_PENDING_REPLAY
                    putExtra(ScreenCaptureService.EXTRA_SESSION_ID, session.sessionId)
                })
            }
            .show()
    }

    private fun showPlanANoMatchDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("未自动找到本次录屏对应的系统录音")
            .setMessage(
                "已为你保留无声视频，但系统录音目录里未发现与本次录屏时间重叠的新文件。\n\n" +
                    "你也可以直接从本机系统录音列表里挑选一条测试合成："
            )
            .setPositiveButton("从本机录音列表选择") { _, _ ->
                showSystemRecordingPickerDialog()
            }
            .setNegativeButton("知道了", null)
            .show()
    }

    private fun showManualOffsetDialog(audioUri: Uri, overrideName: String? = null) {
        val raw = RecorderStateHolder.state.value.pendingRawVideo ?: return
        val audioName = overrideName ?: queryDisplayName(audioUri) ?: "选定音频"
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            hint = "0.0"
            setText("0.0")
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("音画偏移微调（秒）")
            .setMessage(
                "已选音频：$audioName\n\n" +
                    "• 填 0：音频与视频同时对齐开始\n" +
                    "• 填正数（如 5.0）：音频比录屏早开始 5 秒，自动裁掉音频前 5 秒\n" +
                    "• 填负数（如 -2.0）：音频比录屏晚开始 2 秒"
            )
            .setView(input)
            .setPositiveButton("开始合成") { _, _ ->
                val sec = input.text.toString().toDoubleOrNull() ?: 0.0
                PlanACoordinator.manualMux(applicationContext, raw, audioUri, audioName, (sec * 1000.0).toLong())
            }
            .setNegativeButton("取消", null)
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
