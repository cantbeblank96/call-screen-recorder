package com.callrecorder.screen.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.callrecorder.screen.MainActivity
import com.callrecorder.screen.R
import com.callrecorder.screen.databinding.FragmentSettingsBinding
import com.callrecorder.screen.guide.DeviceGuideActivity
import com.callrecorder.screen.guide.DeviceGuideProvider
import com.callrecorder.screen.i18n.LanguageManager
import com.callrecorder.screen.i18n.tr
import com.callrecorder.screen.mux.CallRecordingScanner
import com.callrecorder.screen.mux.PlanACompatLevel
import com.callrecorder.screen.mux.PlanACompatibilityChecker
import com.callrecorder.screen.recorder.AppSettings
import com.callrecorder.screen.recorder.AudioSourceOptions
import com.callrecorder.screen.recorder.GallerySaver
import com.callrecorder.screen.recorder.RecordMode
import com.callrecorder.screen.recorder.SavedVideoItem
import com.callrecorder.screen.recorder.VideoQuality
import com.callrecorder.screen.recorder.VideoTreeStore
import com.callrecorder.screen.shizuku.ShizukuInstaller
import com.callrecorder.screen.shizuku.ShizukuManager
import com.callrecorder.screen.shizuku.ShizukuSetupStage
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Cleanly structured Settings tab:
 * - Group 1: Common Recording Settings (Mode, Quality/FPS, Save Location, Replay Buffer duration)
 * - Group 2: Collapsible Advanced Engine Settings (Plan B & Plan A collapsed by default)
 * - Group 3: General & Help (App Language Switcher zh-CN / zh-TW / en + Per-Device Guide)
 */
class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    private val hostActivity get() = requireActivity() as MainActivity

    private var planBExpanded: Boolean = false
    private var planAExpanded: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupListeners()
        refreshAllUi()
    }

    override fun onResume() {
        super.onResume()
        refreshAllUi()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    fun refreshAllUi() {
        if (_binding == null) return
        val ctx = requireContext()

        val mode = AppSettings.getRecordMode(ctx)
        binding.settingsModeGroup.check(
            if (mode == RecordMode.PLAN_B_SHIZUKU_REALTIME) R.id.btnSettingsModeB else R.id.btnSettingsModeA
        )

        val spaceSaving = AppSettings.isSpaceSavingCallMode(ctx)
        val useHevc = AppSettings.getUseHevcEncoder(ctx)
        val quality = AppSettings.getVideoQuality(ctx)
        binding.btnPickQuality.text = if (spaceSaving) {
            tr("720P · 省空间", "720P · Compact", "720P · 省空間")
        } else if (quality == VideoQuality.HD_720P) {
            "720P"
        } else {
            "1080P"
        }
        val fps = AppSettings.getVideoFps(ctx)
        binding.btnPickFps.text = if (spaceSaving) tr("15 FPS · 省空间", "15 FPS · Compact", "15 FPS · 省空間") else "$fps FPS"
        binding.btnPickQuality.isEnabled = !spaceSaving
        binding.btnPickFps.isEnabled = !spaceSaving
        binding.btnPickQuality.alpha = if (spaceSaving) 0.55f else 1.0f
        binding.btnPickFps.alpha = if (spaceSaving) 0.55f else 1.0f

        binding.switchSpaceSavingMode.setOnCheckedChangeListener(null)
        binding.switchSpaceSavingMode.isChecked = spaceSaving
        binding.switchSpaceSavingMode.setOnCheckedChangeListener { _, checked ->
            AppSettings.setSpaceSavingCallMode(requireContext(), checked)
            refreshAllUi()
            Toast.makeText(
                requireContext(),
                if (checked) {
                    tr("已开启省空间模式", "Space-Saving Mode enabled", "已開啟省空間模式")
                } else {
                    tr("已关闭省空间模式", "Space-Saving Mode disabled", "已關閉省空間模式")
                },
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.switchUseHevc.setOnCheckedChangeListener(null)
        binding.switchUseHevc.isChecked = useHevc
        binding.switchUseHevc.setOnCheckedChangeListener { _, checked ->
            AppSettings.setUseHevcEncoder(requireContext(), checked)
            Toast.makeText(
                requireContext(),
                if (checked) {
                    tr("已启用 H.265 (HEVC) 硬件编码", "H.265 (HEVC) hardware encoding enabled", "已啟用 H.265 (HEVC) 硬體編碼")
                } else {
                    tr("已切回通用 H.264 编码", "Switched back to H.264 encoding", "已切回通用 H.264 編碼")
                },
                Toast.LENGTH_SHORT
            ).show()
        }

        val freeGb = AppSettings.getAvailableStorageBytes() / (1024.0 * 1024.0 * 1024.0)
        val lowWarn = if (AppSettings.getAvailableStorageBytes() < AppSettings.LOW_STORAGE_THRESHOLD_BYTES) {
            tr(" · 空间偏紧", " · Low", " · 空間偏緊")
        } else {
            ""
        }
        binding.tvStorageFreeHint.text = tr("手机剩余空间：%.1f GB%s", "Free storage: %.1f GB%s", "手機剩餘空間：%.1f GB%s").format(freeGb, lowWarn)

        val saveRel = AppSettings.getSaveRelativeDir(ctx)
        binding.tvSaveLocationSummary.text = "/storage/emulated/0/$saveRel"

        val replayMins = AppSettings.getReplayMinutes(ctx)
        binding.sliderReplayMinutes.value = replayMins.toFloat()
        binding.tvReplaySliderLabel.text = getString(R.string.settings_replay_slider, replayMins)

        val gain = AppSettings.getAudioGain(ctx)
        binding.sliderSettingsGain.value = gain
        binding.tvSettingsGainLabel.text = getString(R.string.settings_gain_slider, "%.1f".format(gain))

        val src = AudioSourceOptions.byId(AppSettings.getAudioSource(ctx))
        binding.tvSettingsAudioSummary.text = getString(R.string.settings_audio_summary, src.displayTitle(ctx), src.displayDescription(ctx))

        val shizukuShort: String
        when (ShizukuInstaller.getStage(ctx)) {
            ShizukuSetupStage.NOT_INSTALLED -> {
                shizukuShort = getString(R.string.settings_shizuku_short_not_installed)
                binding.tvSettingsShizukuStatus.text = getString(R.string.settings_shizuku_status_not_installed)
                binding.btnSettingsShizuku.text = getString(R.string.settings_shizuku_btn_install)
            }
            ShizukuSetupStage.INSTALLED_NOT_RUNNING -> {
                shizukuShort = getString(R.string.settings_shizuku_short_not_running)
                binding.tvSettingsShizukuStatus.text = getString(R.string.settings_shizuku_status_not_running)
                binding.btnSettingsShizuku.text = getString(R.string.settings_shizuku_btn_activate)
            }
            ShizukuSetupStage.RUNNING_NOT_AUTHORIZED -> {
                shizukuShort = getString(R.string.settings_shizuku_short_not_auth)
                binding.tvSettingsShizukuStatus.text = getString(R.string.settings_shizuku_status_not_auth)
                binding.btnSettingsShizuku.text = getString(R.string.settings_shizuku_btn_auth)
            }
            ShizukuSetupStage.READY -> {
                shizukuShort = getString(R.string.settings_shizuku_short_ready)
                binding.tvSettingsShizukuStatus.text = getString(R.string.settings_shizuku_status_ready, ShizukuManager.getUid())
                binding.btnSettingsShizuku.text = getString(R.string.settings_shizuku_btn_ok)
            }
        }
        binding.tvPlanBCollapsedSummary.text = "$shizukuShort · ${src.displayTitle(ctx)} · ${"%.1f".format(gain)}x"

        applyExpandState()
        refreshPlanAStatus()

        val currentLang = LanguageManager.getSavedLanguage(ctx)
        binding.tvSettingsLanguageValue.text = LanguageManager.displayNameFor(currentLang)

        val brandKey = DeviceGuideProvider.detectCurrentBrandKey()
        val brandLabel = DeviceGuideProvider.ALL_BRAND_KEYS.firstOrNull { it.first == brandKey }?.second ?: Build.MANUFACTURER
        binding.tvSettingsGuideSubtitle.text = "$brandLabel · Android ${Build.VERSION.RELEASE}"
    }

    private fun applyExpandState() {
        binding.bodyPlanBAdvanced.visibility = if (planBExpanded) View.VISIBLE else View.GONE
        binding.tvPlanBExpandArrow.text = getString(if (planBExpanded) R.string.common_collapse else R.string.common_expand)

        binding.bodyPlanAAdvanced.visibility = if (planAExpanded) View.VISIBLE else View.GONE
        binding.tvPlanAExpandArrow.text = getString(if (planAExpanded) R.string.common_collapse else R.string.common_expand)
    }

    private fun refreshPlanAStatus() {
        val ctx = requireContext()
        val compat = PlanACompatibilityChecker.check(ctx)
        binding.tvPlanACollapsedSummary.text = compat.title
        val compatBanner = "${compat.title}\n${compat.detail}\n"

        if (!hostActivity.hasAllFilesAccess()) {
            binding.tvSettingsPlanAStatus.text = "$compatBanner\n${getString(R.string.settings_plan_a_no_all_files)}"
            return
        }
        val appCtx = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val dirs = CallRecordingScanner.getExistingScanDirs(appCtx)
            val recent = CallRecordingScanner.listRecentRecordings(appCtx, 5)
            val dirText = dirs.joinToString("\n") { "• ${it.absolutePath}" }.ifEmpty { "-" }
            withContext(Dispatchers.Main) {
                if (_binding != null) {
                    binding.tvSettingsPlanAStatus.text = "$compatBanner\n${getString(R.string.settings_plan_a_has_all_files, recent.size)}\n$dirText"
                }
            }
        }
    }

    private fun setupListeners() {
        binding.headerPlanBAdvanced.setOnClickListener {
            planBExpanded = !planBExpanded
            applyExpandState()
        }

        binding.headerPlanAAdvanced.setOnClickListener {
            planAExpanded = !planAExpanded
            applyExpandState()
        }

        binding.btnSettingsPickLanguage.setOnClickListener { showLanguagePicker() }

        binding.btnSettingsOpenGuide.setOnClickListener {
            startActivity(Intent(requireContext(), DeviceGuideActivity::class.java))
        }

        binding.settingsModeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = if (checkedId == R.id.btnSettingsModeB) {
                RecordMode.PLAN_B_SHIZUKU_REALTIME
            } else {
                RecordMode.PLAN_A_SYSTEM_MUX
            }
            AppSettings.setRecordMode(requireContext(), mode)
            if (mode == RecordMode.PLAN_A_SYSTEM_MUX) {
                val compat = PlanACompatibilityChecker.check(requireContext())
                if (compat.level != PlanACompatLevel.SUPPORTED_WECHAT) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(compat.title)
                        .setMessage(compat.detail)
                        .setPositiveButton(tr("切回 Shizuku 双录", "Switch to Shizuku", "切回 Shizuku 雙錄")) { _, _ ->
                            AppSettings.setRecordMode(requireContext(), RecordMode.PLAN_B_SHIZUKU_REALTIME)
                            binding.settingsModeGroup.check(R.id.btnSettingsModeB)
                        }
                        .setNegativeButton(tr("继续使用", "Continue", "繼續使用"), null)
                        .show()
                }
            }
        }

        binding.btnPickQuality.setOnClickListener {
            val items = arrayOf("720P HD", "1080P Full HD")
            val cur = VideoQuality.entries.indexOf(AppSettings.getVideoQuality(requireContext())).coerceAtLeast(0)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.settings_pick_quality_title))
                .setSingleChoiceItems(items, cur) { d, which ->
                    AppSettings.setVideoQuality(requireContext(), VideoQuality.entries[which])
                    refreshAllUi()
                    d.dismiss()
                }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
        }

        binding.btnPickFps.setOnClickListener {
            val options = arrayOf("30 FPS", "24 FPS")
            val cur = if (AppSettings.getVideoFps(requireContext()) == 30) 0 else 1
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.settings_pick_fps_title))
                .setSingleChoiceItems(options, cur) { d, which ->
                    AppSettings.setVideoFps(requireContext(), if (which == 0) 30 else 24)
                    refreshAllUi()
                    d.dismiss()
                }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
        }

        binding.btnPickSaveLocation.setOnClickListener { showSaveLocationPicker() }

        binding.sliderReplayMinutes.addOnChangeListener { _, value, _ ->
            val mins = value.toInt()
            AppSettings.setReplayMinutes(requireContext(), mins)
            binding.tvReplaySliderLabel.text = getString(R.string.settings_replay_slider, mins)
        }

        binding.btnSettingsShizuku.setOnClickListener {
            hostActivity.handleShizukuWizardClick()
        }

        binding.btnSettingsAudioSource.setOnClickListener {
            val ctx = requireContext()
            val items = AudioSourceOptions.ALL.map { "${it.displayTitle(ctx)}\n${it.displayDescription(ctx)}" }.toTypedArray()
            val cur = AudioSourceOptions.ALL.indexOfFirst {
                it.sourceId == AppSettings.getAudioSource(ctx)
            }.coerceAtLeast(0)
            MaterialAlertDialogBuilder(ctx)
                .setTitle(getString(R.string.settings_pick_audio_title))
                .setSingleChoiceItems(items, cur) { d, which ->
                    AppSettings.setAudioSource(ctx, AudioSourceOptions.ALL[which].sourceId)
                    refreshAllUi()
                    d.dismiss()
                }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
        }

        binding.sliderSettingsGain.addOnChangeListener { _, value, _ ->
            val ctx = requireContext()
            AppSettings.setAudioGain(ctx, value)
            binding.tvSettingsGainLabel.text = getString(R.string.settings_gain_slider, "%.1f".format(value))
            val src = AudioSourceOptions.byId(AppSettings.getAudioSource(ctx))
            val stage = ShizukuInstaller.getStage(ctx)
            val short = if (stage == ShizukuSetupStage.READY) getString(R.string.settings_shizuku_short_ready) else "Shizuku"
            binding.tvPlanBCollapsedSummary.text = "$short · ${src.displayTitle(ctx)} · ${"%.1f".format(value)}x"
        }

        binding.btnSettingsAllFiles.setOnClickListener {
            hostActivity.requestStorageOrAllFilesPermission()
        }

        binding.btnSettingsCustomDir.setOnClickListener {
            val input = EditText(requireContext()).apply {
                hint = "/storage/emulated/0/Sounds/CallRecord"
                setText(CallRecordingScanner.getCustomDir(requireContext()) ?: "")
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(tr("自定义系统录音目录", "Custom Call Recording Folder", "自訂系統錄音目錄"))
                .setMessage(
                    tr(
                        "输入保存通话/微信录音的绝对路径（留空则仅使用内置目录）：",
                        "Enter the absolute path for call/WeChat recordings (leave blank for defaults):",
                        "輸入儲存通話／微信錄音的絕對路徑（留空則僅使用內建目錄）："
                    )
                )
                .setView(input)
                .setPositiveButton(getString(R.string.common_save)) { _, _ ->
                    CallRecordingScanner.setCustomDir(requireContext(), input.text.toString())
                    refreshPlanAStatus()
                }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
        }
    }

    private fun showLanguagePicker() {
        val ctx = requireContext()
        val labels = arrayOf("简体中文", "繁體中文", "English")
        val tags = arrayOf(LanguageManager.LANG_ZH_CN, LanguageManager.LANG_ZH_TW, LanguageManager.LANG_EN)
        val cur = tags.indexOf(LanguageManager.getSavedLanguage(ctx)).coerceAtLeast(0)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(getString(R.string.settings_language_title))
            .setSingleChoiceItems(labels, cur) { dialog, which ->
                dialog.dismiss()
                val chosenTag = tags[which]
                if (chosenTag != LanguageManager.getSavedLanguage(ctx)) {
                    LanguageManager.setLanguage(ctx, chosenTag)
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun showSaveLocationPicker() {
        val ctx = requireContext()
        val presets = arrayOf(
            tr("Movies/CallScreenRecorder · 默认", "Movies/CallScreenRecorder · Default", "Movies/CallScreenRecorder · 預設"),
            tr("DCIM/CallScreenRecorder · 相册", "DCIM/CallScreenRecorder · Gallery", "DCIM/CallScreenRecorder · 相簿"),
            "Movies/WeChatScreenRecords",
            tr("自定义目录…", "Custom folder…", "自訂目錄…")
        )
        val presetValues = arrayOf(
            "Movies/CallScreenRecorder",
            "DCIM/CallScreenRecorder",
            "Movies/WeChatScreenRecords"
        )
        val current = AppSettings.getSaveRelativeDir(ctx)
        val checkedIdx = presetValues.indexOfFirst { it.equals(current, ignoreCase = true) }
            .let { if (it >= 0) it else 3 }

        MaterialAlertDialogBuilder(ctx)
            .setTitle(getString(R.string.settings_save_location))
            .setSingleChoiceItems(presets, checkedIdx) { dialog, which ->
                dialog.dismiss()
                if (which < presetValues.size) {
                    applyNewSaveLocationAndPromptMigration(current, presetValues[which])
                } else {
                    val input = EditText(ctx).apply {
                        hint = "Movies/MyCallVideos or DCIM/CallRec"
                        setText(current)
                        isSingleLine = true
                    }
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle(getString(R.string.settings_save_location))
                        .setMessage(
                            tr(
                                "受 Android 10+ 媒体库规范限制，保存路径需位于 Movies/ 或 DCIM/ 下（只填文件夹名会自动放入 Movies/）：",
                                "Due to Android 10+ MediaStore rules, the path must be under Movies/ or DCIM/ (a folder name alone is placed under Movies/):",
                                "受 Android 10+ 媒體庫規範限制，儲存路徑需位於 Movies/ 或 DCIM/ 下（只填資料夾名會自動放入 Movies/）："
                            )
                        )
                        .setView(input)
                        .setPositiveButton(getString(R.string.common_save)) { _, _ ->
                            applyNewSaveLocationAndPromptMigration(current, input.text.toString())
                        }
                        .setNegativeButton(getString(R.string.common_cancel), null)
                        .show()
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun applyNewSaveLocationAndPromptMigration(oldDir: String, rawNewDir: String) {
        val ctx = requireContext()
        AppSettings.setSaveRelativeDir(ctx, rawNewDir)
        val newDir = AppSettings.getSaveRelativeDir(ctx)
        refreshAllUi()

        if (newDir.equals(oldDir, ignoreCase = true)) {
            Toast.makeText(
                ctx,
                tr(
                    "保存路径保持不变：/storage/emulated/0/$newDir",
                    "Save location unchanged: /storage/emulated/0/$newDir",
                    "儲存路徑保持不變：/storage/emulated/0/$newDir"
                ),
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val appCtx = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val candidates = GallerySaver.listVideosNotInDir(appCtx, newDir)
            withContext(Dispatchers.Main) {
                if (!isAdded) return@withContext
                if (candidates.isEmpty()) {
                    Toast.makeText(
                        requireContext(),
                        tr(
                            "已修改保存位置：/storage/emulated/0/$newDir",
                            "Save location updated: /storage/emulated/0/$newDir",
                            "已修改儲存位置：/storage/emulated/0/$newDir"
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@withContext
                }
                val totalMb = candidates.sumOf { it.sizeBytes } / (1024.0 * 1024.0)
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(tr("迁移历史视频？", "Migrate Existing Videos?", "遷移歷史影片？"))
                    .setMessage(
                        tr(
                            "保存位置已改为：\n/storage/emulated/0/$newDir\n\n" +
                                "原目录还有 ${candidates.size} 个历史视频（%.1f MB），是否一键迁移？",
                            "Save location changed to:\n/storage/emulated/0/$newDir\n\n" +
                                "${candidates.size} existing videos (%.1f MB) remain in the previous folder. Migrate them now?",
                            "儲存位置已改為：\n/storage/emulated/0/$newDir\n\n" +
                                "原目錄還有 ${candidates.size} 個歷史影片（%.1f MB），是否一鍵遷移？"
                        ).format(totalMb)
                    )
                    .setPositiveButton(tr("一键迁移 (${candidates.size})", "Migrate All (${candidates.size})", "一鍵遷移 (${candidates.size})")) { _, _ ->
                        runHistoricalVideoMigration(candidates, newDir)
                    }
                    .setNegativeButton(tr("暂不迁移", "Skip", "暫不遷移")) { _, _ ->
                        Toast.makeText(
                            requireContext(),
                            tr("已修改保存位置", "Save location updated", "已修改儲存位置"),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    .show()
            }
        }
    }

    private fun runHistoricalVideoMigration(videos: List<SavedVideoItem>, targetDir: String) {
        val ctx = requireContext()
        val appCtx = ctx.applicationContext
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(12))
        }
        val tvStatus = TextView(ctx).apply {
            text = tr(
                "正在迁移历史视频至 /storage/emulated/0/$targetDir …",
                "Migrating videos to /storage/emulated/0/$targetDir …",
                "正在遷移歷史影片至 /storage/emulated/0/$targetDir …"
            )
            textSize = 13f
            setPadding(0, 0, 0, dp(10))
        }
        val pb = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = videos.size.coerceAtLeast(1)
            progress = 0
        }
        val tvCount = TextView(ctx).apply {
            text = "0 / ${videos.size}"
            textSize = 12f
            alpha = 0.75f
            setPadding(0, dp(6), 0, 0)
        }
        box.addView(tvStatus)
        box.addView(pb)
        box.addView(tvCount)

        val dlg = MaterialAlertDialogBuilder(ctx)
            .setTitle(tr("📦 正在迁移历史视频", "📦 Migrating Videos", "📦 正在遷移歷史影片"))
            .setView(box)
            .setCancelable(false)
            .show()

        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            var okCount = 0
            var copiedKeepOldCount = 0
            var failCount = 0
            videos.forEachIndexed { idx, item ->
                withContext(Dispatchers.Main) {
                    if (dlg.isShowing) {
                        tvStatus.text = tr("正在迁移：${item.displayName}", "Migrating: ${item.displayName}", "正在遷移：${item.displayName}")
                        pb.progress = idx
                        tvCount.text = "${idx} / ${videos.size}"
                    }
                }
                val res = GallerySaver.migrateVideoToDir(appCtx, item, targetDir)
                if (res.ok && res.newUri != null) {
                    VideoTreeStore.updateNodeAfterMigration(
                        context = appCtx,
                        oldMediaStoreId = item.id,
                        newMediaStoreId = res.newMediaStoreId,
                        newUri = res.newUri,
                        newRelativePath = targetDir
                    )
                    if (res.status == GallerySaver.MigrationStatus.COPIED_OLD_KEEP) {
                        copiedKeepOldCount++
                    } else {
                        okCount++
                    }
                } else {
                    failCount++
                }
            }
            withContext(Dispatchers.Main) {
                if (dlg.isShowing) dlg.dismiss()
                if (!isAdded) return@withContext
                val msg = buildString {
                    if (failCount == 0 && copiedKeepOldCount == 0) {
                        append(
                            tr(
                                "已成功将全部 $okCount 个历史录像完整迁移至：\n/storage/emulated/0/$targetDir",
                                "Successfully migrated all $okCount videos to:\n/storage/emulated/0/$targetDir",
                                "已成功將全部 $okCount 個歷史錄影完整遷移至：\n/storage/emulated/0/$targetDir"
                            )
                        )
                    } else {
                        append(tr("迁移结果统计：\n", "Migration summary:\n", "遷移結果統計：\n"))
                        append(tr("• 完整迁移：$okCount 个\n", "• Migrated: $okCount\n", "• 完整遷移：$okCount 個\n"))
                        if (copiedKeepOldCount > 0) {
                            append(
                                tr(
                                    "• 已复制到新目录（旧目录副本因系统权限未删）：$copiedKeepOldCount 个\n",
                                    "• Copied (old copy kept due to OS permissions): $copiedKeepOldCount\n",
                                    "• 已複製到新目錄（舊目錄副本因系統權限未刪）：$copiedKeepOldCount 個\n"
                                )
                            )
                        }
                        if (failCount > 0) {
                            append(
                                tr(
                                    "• 未迁移（失败）：$failCount 个（原文件已完整保留，可稍后重试）",
                                    "• Failed: $failCount (originals preserved, retry later)",
                                    "• 未遷移（失敗）：$failCount 個（原檔案已完整保留，可稍後重試）"
                                )
                            )
                        }
                    }
                }
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(tr("✅ 历史视频迁移完成", "✅ Video Migration Complete", "✅ 歷史影片遷移完成"))
                    .setMessage(msg)
                    .setPositiveButton(tr("知道了", "OK", "知道了"), null)
                    .show()
            }
        }
    }
}
