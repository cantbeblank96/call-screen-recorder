package com.callrecorder.screen.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.callrecorder.screen.MainActivity
import com.callrecorder.screen.R
import com.callrecorder.screen.databinding.FragmentSettingsBinding
import com.callrecorder.screen.guide.DeviceGuideActivity
import com.callrecorder.screen.guide.DeviceGuideProvider
import com.callrecorder.screen.mux.CallRecordingScanner
import com.callrecorder.screen.mux.PlanACompatLevel
import com.callrecorder.screen.mux.PlanACompatibilityChecker
import com.callrecorder.screen.recorder.AppSettings
import com.callrecorder.screen.recorder.AudioSourceOptions
import com.callrecorder.screen.recorder.RecordMode
import com.callrecorder.screen.recorder.VideoQuality
import com.callrecorder.screen.shizuku.ShizukuInstaller
import com.callrecorder.screen.shizuku.ShizukuManager
import com.callrecorder.screen.shizuku.ShizukuSetupStage
import com.callrecorder.screen.sponsor.SponsorActivity
import com.callrecorder.screen.sponsor.SponsorConfig
import com.callrecorder.screen.sponsor.SponsorManager
import com.callrecorder.screen.sponsor.SponsorSplashDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    private val hostActivity get() = requireActivity() as MainActivity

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

        val quality = AppSettings.getVideoQuality(ctx)
        binding.btnPickQuality.text = if (quality == VideoQuality.HD_720P) "清晰度：720P" else "清晰度：1080P"
        val fps = AppSettings.getVideoFps(ctx)
        binding.btnPickFps.text = "帧率：$fps FPS"

        val saveRel = AppSettings.getSaveRelativeDir(ctx)
        binding.tvSaveLocationSummary.text = "/storage/emulated/0/$saveRel"

        val replayMins = AppSettings.getReplayMinutes(ctx)
        binding.sliderReplayMinutes.value = replayMins.toFloat()
        binding.tvReplaySliderLabel.text = "回溯缓存最大时长：$replayMins 分钟"

        val gain = AppSettings.getAudioGain(ctx)
        binding.sliderSettingsGain.value = gain
        binding.tvSettingsGainLabel.text = "录音音量增益：${"%.1f".format(gain)}x"

        val src = AudioSourceOptions.byId(AppSettings.getAudioSource(ctx))
        binding.tvSettingsAudioSummary.text = "当前音频源：${src.title}\n${src.description}"

        when (ShizukuInstaller.getStage(ctx)) {
            ShizukuSetupStage.NOT_INSTALLED -> {
                binding.tvSettingsShizukuStatus.text = "状态：未安装 Shizuku（点下方一键离线安装）"
                binding.btnSettingsShizuku.text = "① 一键安装 Shizuku"
            }
            ShizukuSetupStage.INSTALLED_NOT_RUNNING -> {
                binding.tvSettingsShizukuStatus.text = "状态：已安装 Shizuku，但服务未运行"
                binding.btnSettingsShizuku.text = "② 打开激活"
            }
            ShizukuSetupStage.RUNNING_NOT_AUTHORIZED -> {
                binding.tvSettingsShizukuStatus.text = "状态：Shizuku 服务已运行，等待授权"
                binding.btnSettingsShizuku.text = "③ 一键授权"
            }
            ShizukuSetupStage.READY -> {
                binding.tvSettingsShizukuStatus.text = "✅ 已授权（UID ${ShizukuManager.getUid()}）"
                binding.btnSettingsShizuku.text = "状态正常"
            }
        }

        refreshPlanAStatus()
        refreshSponsorStatus()

        val brandKey = DeviceGuideProvider.detectCurrentBrandKey()
        val brandLabel = DeviceGuideProvider.ALL_BRAND_KEYS.firstOrNull { it.first == brandKey }?.second ?: Build.MANUFACTURER
        binding.tvSettingsGuideSubtitle.text = "已识别：$brandLabel · 一步一步直达系统设置"

        binding.tvDeviceAbout.text = buildString {
            append("通话录屏助手 v0.7.0\n")
            append("设备：${Build.MANUFACTURER} ${Build.MODEL}\n")
            append("系统：Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        }
    }

    private fun refreshSponsorStatus() {
        val ctx = requireContext()
        val supporter = SponsorManager.getSupporterStatus(ctx)
        val serverUrl = SponsorManager.getServerBaseUrl(ctx)
        val viewed = SponsorManager.getMonthlyViewCount(ctx)
        binding.tvSponsorStatus.text = if (supporter.isSupporter) {
            val expText = if (supporter.expiresAtSec == 0L) {
                "永久有效"
            } else {
                val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
                "有效期至 ${fmt.format(Date(supporter.expiresAtSec * 1000L))}"
            }
            "✅ 感谢支持！${supporter.levelTitle} · 已累计 ${SponsorManager.formatYuan(supporter.totalAmountFen)}（$expText）"
        } else {
            val serverHint = if (serverUrl.isEmpty()) "后端未配置（当前完全静默免打扰）" else "后端已连接：$serverUrl"
            "全部功能免费开源，零第三方广告 SDK。\n本月开屏展示：$viewed / ${SponsorConfig.DEFAULT_MONTHLY_CAP} 次 · 累计满 ¥10 自动永久免打扰。\n$serverHint"
        }
    }

    private fun refreshPlanAStatus() {
        val ctx = requireContext().applicationContext
        val compat = PlanACompatibilityChecker.check(ctx)
        val compatBanner = "${compat.title}\n${compat.detail}\n"

        if (!hostActivity.hasAllFilesAccess()) {
            binding.tvSettingsPlanAStatus.text = "$compatBanner\n文件权限：尚未授权“所有文件访问权限”"
            return
        }
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val dirs = CallRecordingScanner.getExistingScanDirs(ctx)
            val recent = CallRecordingScanner.listRecentRecordings(ctx, 5)
            val dirText = dirs.joinToString("\n") { "• ${it.absolutePath}" }.ifEmpty { "（未发现默认录音目录）" }
            withContext(Dispatchers.Main) {
                if (_binding != null) {
                    binding.tvSettingsPlanAStatus.text = "$compatBanner\n已授权文件访问（检测到 ${recent.size}+ 条本地录音）：\n$dirText"
                }
            }
        }
    }

    private fun setupListeners() {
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
                        .setPositiveButton("切回方案 B（推荐）") { _, _ ->
                            AppSettings.setRecordMode(requireContext(), RecordMode.PLAN_B_SHIZUKU_REALTIME)
                            binding.settingsModeGroup.check(R.id.btnSettingsModeB)
                        }
                        .setNegativeButton("仍保持方案 A", null)
                        .show()
                }
            }
        }

        binding.btnPickQuality.setOnClickListener {
            val items = VideoQuality.entries.map { it.label }.toTypedArray()
            val cur = VideoQuality.entries.indexOf(AppSettings.getVideoQuality(requireContext())).coerceAtLeast(0)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("选择录屏清晰度")
                .setSingleChoiceItems(items, cur) { d, which ->
                    AppSettings.setVideoQuality(requireContext(), VideoQuality.entries[which])
                    refreshAllUi()
                    d.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.btnPickFps.setOnClickListener {
            val options = arrayOf("30 FPS（流畅推荐）", "24 FPS（更省空间，适合长时间回溯）")
            val cur = if (AppSettings.getVideoFps(requireContext()) == 30) 0 else 1
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("选择录屏帧率")
                .setSingleChoiceItems(options, cur) { d, which ->
                    AppSettings.setVideoFps(requireContext(), if (which == 0) 30 else 24)
                    refreshAllUi()
                    d.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.btnPickSaveLocation.setOnClickListener { showSaveLocationPicker() }

        binding.sliderReplayMinutes.addOnChangeListener { _, value, _ ->
            val mins = value.toInt()
            AppSettings.setReplayMinutes(requireContext(), mins)
            binding.tvReplaySliderLabel.text = "回溯缓存最大时长：$mins 分钟"
        }

        binding.btnSettingsShizuku.setOnClickListener {
            hostActivity.handleShizukuWizardClick()
        }

        binding.btnSettingsAudioSource.setOnClickListener {
            val items = AudioSourceOptions.ALL.map { "${it.title}\n${it.description}" }.toTypedArray()
            val cur = AudioSourceOptions.ALL.indexOfFirst {
                it.sourceId == AppSettings.getAudioSource(requireContext())
            }.coerceAtLeast(0)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("选择方案 B 音频源")
                .setSingleChoiceItems(items, cur) { d, which ->
                    AppSettings.setAudioSource(requireContext(), AudioSourceOptions.ALL[which].sourceId)
                    refreshAllUi()
                    d.dismiss()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.sliderSettingsGain.addOnChangeListener { _, value, _ ->
            AppSettings.setAudioGain(requireContext(), value)
            binding.tvSettingsGainLabel.text = "录音音量增益：${"%.1f".format(value)}x"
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
                .setTitle("自定义系统录音目录")
                .setMessage("输入保存通话/微信录音的绝对路径（留空则仅使用内置目录）：")
                .setView(input)
                .setPositiveButton("保存") { _, _ ->
                    CallRecordingScanner.setCustomDir(requireContext(), input.text.toString())
                    refreshPlanAStatus()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.btnOpenSponsorCenter.setOnClickListener {
            startActivity(Intent(requireContext(), SponsorActivity::class.java))
        }

        binding.btnPreviewSponsor.setOnClickListener {
            SponsorSplashDialog.show(requireContext(), SponsorManager.defaultPreviewCard(), 1, isPreview = true)
        }

        binding.btnSponsorServerUrl.setOnClickListener {
            val input = EditText(requireContext()).apply {
                hint = "https://api.yourdomain.com"
                setText(SponsorManager.getServerBaseUrl(requireContext()))
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("配置个人赞助后端地址")
                .setMessage("填入你自部署 server/ 的 HTTPS 地址（留空则不请求后端、完全离线静默运行）：")
                .setView(input)
                .setPositiveButton("保存") { _, _ ->
                    SponsorManager.setCustomServerBaseUrl(requireContext(), input.text.toString())
                    refreshSponsorStatus()
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun showSaveLocationPicker() {
        val ctx = requireContext()
        val presets = arrayOf(
            "Movies/CallScreenRecorder（默认推荐）",
            "DCIM/CallScreenRecorder（相册可见）",
            "Movies/WeChatScreenRecords（微信录屏专夹）",
            "自定义目录名称…"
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
            .setTitle("选择视频保存位置")
            .setSingleChoiceItems(presets, checkedIdx) { dialog, which ->
                dialog.dismiss()
                if (which < presetValues.size) {
                    val saved = AppSettings.setSaveRelativeDir(ctx, presetValues[which])
                    refreshAllUi()
                    Toast.makeText(ctx, "保存位置已更新为 /storage/emulated/0/$saved", Toast.LENGTH_SHORT).show()
                } else {
                    val input = EditText(ctx).apply {
                        hint = "例如 Movies/MyCallVideos 或 DCIM/CallRec"
                        setText(current)
                    }
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle("自定义视频保存目录")
                        .setMessage("受 Android 10+ 系统媒体库规范限制，保存路径需位于 Movies/ 或 DCIM/ 下（只填文件夹名会自动放入 Movies/）：")
                        .setView(input)
                        .setPositiveButton("保存") { _, _ ->
                            val saved = AppSettings.setSaveRelativeDir(ctx, input.text.toString())
                            refreshAllUi()
                            Toast.makeText(ctx, "保存位置已更新为 /storage/emulated/0/$saved", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
