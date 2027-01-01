package com.callrecorder.screen.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.callrecorder.screen.MainActivity
import com.callrecorder.screen.R
import com.callrecorder.screen.databinding.FragmentRecordBinding
import com.callrecorder.screen.guide.DeviceGuideActivity
import com.callrecorder.screen.i18n.tr
import com.callrecorder.screen.mux.PlanACompatLevel
import com.callrecorder.screen.mux.PlanACompatibilityChecker
import com.callrecorder.screen.mux.PlanACoordinator
import com.callrecorder.screen.recorder.AppSettings
import com.callrecorder.screen.recorder.AutoCallScope
import com.callrecorder.screen.recorder.GallerySaver
import com.callrecorder.screen.recorder.RecordMode
import com.callrecorder.screen.recorder.RecorderStateHolder
import com.callrecorder.screen.recorder.RecorderUiState
import com.callrecorder.screen.recorder.ScreenCaptureService
import com.callrecorder.screen.recorder.TriggerMode
import com.callrecorder.screen.shizuku.ShizukuInstaller
import com.callrecorder.screen.shizuku.ShizukuManager
import com.callrecorder.screen.shizuku.ShizukuSetupStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class RecordFragment : Fragment() {

    private var _binding: FragmentRecordBinding? = null
    private val binding get() = _binding!!

    private val hostActivity get() = requireActivity() as MainActivity

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentRecordBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        syncUiFromSettings()
        setupListeners()
        observeState()
    }

    override fun onResume() {
        super.onResume()
        syncUiFromSettings()
        refreshHealthBanner()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    fun refreshHealthBanner() {
        if (_binding == null) return
        val ctx = requireContext()
        val mode = AppSettings.getRecordMode(ctx)
        if (mode == RecordMode.PLAN_A_SYSTEM_MUX) {
            binding.tvEngineBadge.text = getString(R.string.record_engine_a)
            binding.cardShizukuBanner.visibility = View.GONE
            val compat = PlanACompatibilityChecker.check(ctx)
            if (compat.level == PlanACompatLevel.SUPPORTED_WECHAT) {
                binding.chipHealthStatus.text = getString(R.string.record_chip_plan_a_ready)
                binding.cardPlanAWarningBanner.visibility = View.GONE
            } else {
                binding.chipHealthStatus.text = getString(R.string.record_chip_plan_a_limited)
                binding.cardPlanAWarningBanner.visibility = View.VISIBLE
                binding.tvPlanAWarningTitle.text = compat.title
                binding.tvPlanAWarningDetail.text = compat.detail
            }
            return
        }

        binding.cardPlanAWarningBanner.visibility = View.GONE
        binding.tvEngineBadge.text = getString(R.string.record_engine_b)
        when (ShizukuInstaller.getStage(ctx)) {
            ShizukuSetupStage.NOT_INSTALLED -> {
                binding.chipHealthStatus.text = getString(R.string.record_chip_shizuku_not_installed)
                binding.cardShizukuBanner.visibility = View.VISIBLE
                binding.tvShizukuBannerMsg.text = getString(R.string.record_banner_step1_msg)
                binding.btnShizukuBannerAction.text = getString(R.string.record_banner_step1_btn)
            }
            ShizukuSetupStage.INSTALLED_NOT_RUNNING -> {
                binding.chipHealthStatus.text = getString(R.string.record_chip_shizuku_not_running)
                binding.cardShizukuBanner.visibility = View.VISIBLE
                binding.tvShizukuBannerMsg.text = getString(R.string.record_banner_step2_msg)
                binding.btnShizukuBannerAction.text = getString(R.string.record_banner_step2_btn)
            }
            ShizukuSetupStage.RUNNING_NOT_AUTHORIZED -> {
                binding.chipHealthStatus.text = getString(R.string.record_chip_shizuku_not_auth)
                binding.cardShizukuBanner.visibility = View.VISIBLE
                binding.tvShizukuBannerMsg.text = getString(R.string.record_banner_step3_msg)
                binding.btnShizukuBannerAction.text = getString(R.string.record_banner_step3_btn)
            }
            ShizukuSetupStage.READY -> {
                binding.chipHealthStatus.text = getString(R.string.record_chip_shizuku_ready)
                binding.cardShizukuBanner.visibility = View.GONE
            }
        }
    }

    private fun syncUiFromSettings() {
        val ctx = requireContext()
        val trigger = AppSettings.getTriggerMode(ctx)
        val scope = AppSettings.getAutoCallScope(ctx)
        val mins = AppSettings.getReplayMinutes(ctx)

        val checkTriggerId = when (trigger) {
            TriggerMode.MANUAL -> R.id.btnTriggerManual
            TriggerMode.AUTO_FULL -> R.id.btnTriggerAuto
            TriggerMode.REPLAY_BUFFER -> R.id.btnTriggerReplay
        }
        if (binding.triggerModeGroup.checkedButtonId != checkTriggerId) {
            binding.triggerModeGroup.check(checkTriggerId)
        }

        val checkScopeId = if (scope == AutoCallScope.WECHAT_ONLY) R.id.chipScopeWeChat else R.id.chipScopeAny
        if (binding.chipGroupScope.checkedChipId != checkScopeId) {
            binding.chipGroupScope.check(checkScopeId)
        }

        binding.tvReplayWindowLabel.text = getString(R.string.record_replay_window_label, mins)
        val chipId = when (mins) {
            3 -> R.id.chipMin3
            5 -> R.id.chipMin5
            10 -> R.id.chipMin10
            15 -> R.id.chipMin15
            20 -> R.id.chipMin20
            else -> View.NO_ID
        }
        if (chipId != View.NO_ID) {
            binding.chipGroupReplayMins.check(chipId)
        } else {
            binding.chipGroupReplayMins.clearCheck()
        }

        val showFloating = AppSettings.getShowFloating(ctx) && Settings.canDrawOverlays(ctx)
        binding.switchFloating.isChecked = showFloating
        val includeInVideo = AppSettings.getIncludeFloatingInVideo(ctx)
        binding.switchIncludeFloatingInVideo.isChecked = includeInVideo
        updateFloatingSubOptionsUi(showFloating, includeInVideo)
        updateTriggerSectionVisibility(trigger)
        renderState(RecorderStateHolder.state.value)
    }

    private fun updateFloatingSubOptionsUi(showFloating: Boolean, includeInVideo: Boolean) {
        binding.switchIncludeFloatingInVideo.visibility = if (showFloating) View.VISIBLE else View.GONE
        binding.tvFloatingCaptureHint.visibility = if (showFloating) View.VISIBLE else View.GONE
        binding.tvFloatingCaptureHint.text = if (includeInVideo) {
            getString(R.string.record_floating_hint_included)
        } else {
            getString(R.string.record_floating_hint_excluded)
        }
    }

    private fun updateTriggerSectionVisibility(trigger: TriggerMode) {
        val mins = AppSettings.getReplayMinutes(requireContext())
        when (trigger) {
            TriggerMode.MANUAL -> {
                binding.tvTriggerDesc.text = getString(R.string.record_desc_manual)
                binding.layoutAutoScopeRow.visibility = View.GONE
                binding.layoutReplayWindowRow.visibility = View.GONE
            }
            TriggerMode.AUTO_FULL -> {
                binding.tvTriggerDesc.text = getString(R.string.record_desc_auto)
                binding.layoutAutoScopeRow.visibility = View.VISIBLE
                binding.layoutReplayWindowRow.visibility = View.GONE
            }
            TriggerMode.REPLAY_BUFFER -> {
                binding.tvTriggerDesc.text = getString(R.string.record_desc_replay, mins)
                binding.layoutAutoScopeRow.visibility = View.VISIBLE
                binding.layoutReplayWindowRow.visibility = View.VISIBLE
            }
        }
    }

    private fun setupListeners() {
        binding.chipHealthStatus.setOnClickListener {
            hostActivity.handleShizukuWizardClick()
        }
        binding.btnShizukuBannerAction.setOnClickListener {
            hostActivity.handleShizukuWizardClick()
        }
        binding.btnOpenDeviceGuide.setOnClickListener {
            startActivity(Intent(requireContext(), DeviceGuideActivity::class.java))
        }
        binding.btnSwitchToPlanB.setOnClickListener {
            AppSettings.setRecordMode(requireContext(), RecordMode.PLAN_B_SHIZUKU_REALTIME)
            refreshHealthBanner()
            Toast.makeText(
                requireContext(),
                tr("已切回 Shizuku 实时双录", "Switched back to Shizuku Realtime Recording", "已切回 Shizuku 即時雙錄"),
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.triggerModeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = when (checkedId) {
                R.id.btnTriggerAuto -> TriggerMode.AUTO_FULL
                R.id.btnTriggerReplay -> TriggerMode.REPLAY_BUFFER
                else -> TriggerMode.MANUAL
            }
            AppSettings.setTriggerMode(requireContext(), mode)
            updateTriggerSectionVisibility(mode)
            renderState(RecorderStateHolder.state.value)
        }

        binding.chipGroupScope.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val scope = if (id == R.id.chipScopeAny) AutoCallScope.ANY_VOIP else AutoCallScope.WECHAT_ONLY
            AppSettings.setAutoCallScope(requireContext(), scope)
        }

        binding.chipGroupReplayMins.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val mins = when (id) {
                R.id.chipMin3 -> 3
                R.id.chipMin5 -> 5
                R.id.chipMin10 -> 10
                R.id.chipMin15 -> 15
                R.id.chipMin20 -> 20
                else -> return@setOnCheckedStateChangeListener
            }
            AppSettings.setReplayMinutes(requireContext(), mins)
            binding.tvReplayWindowLabel.text = getString(R.string.record_replay_window_label, mins)
            updateTriggerSectionVisibility(AppSettings.getTriggerMode(requireContext()))
        }

        binding.switchFloating.setOnCheckedChangeListener { _, isChecked ->
            val ctx = requireContext()
            if (isChecked && !Settings.canDrawOverlays(ctx)) {
                binding.switchFloating.isChecked = false
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${ctx.packageName}")
                )
                Toast.makeText(
                    ctx,
                    tr(
                        "请允许“显示在其他应用上层”以启用悬浮控制球",
                        "Please allow \"Display over other apps\" to enable the floating pill.",
                        "請允許「顯示在其他應用程式上層」以啟用懸浮控制球"
                    ),
                    Toast.LENGTH_SHORT
                ).show()
                startActivity(intent)
            } else {
                AppSettings.setShowFloating(ctx, isChecked)
                updateFloatingSubOptionsUi(isChecked, AppSettings.getIncludeFloatingInVideo(ctx))
            }
        }

        binding.switchIncludeFloatingInVideo.setOnCheckedChangeListener { _, isChecked ->
            val ctx = requireContext()
            AppSettings.setIncludeFloatingInVideo(ctx, isChecked)
            updateFloatingSubOptionsUi(binding.switchFloating.isChecked, isChecked)
        }

        binding.btnPrimaryAction.setOnClickListener {
            val state = RecorderStateHolder.state.value
            val selectedTrigger = AppSettings.getTriggerMode(requireContext())
            when {
                state.isRecording -> hostActivity.stopActiveRecordingOnly()
                state.isMonitoring -> hostActivity.stopAllMonitoring()
                selectedTrigger == TriggerMode.MANUAL -> hostActivity.requestStartManualRecording()
                else -> hostActivity.requestStartAutoMonitor(selectedTrigger)
            }
        }

        binding.btnCommitReplay.setOnClickListener {
            val intent = Intent(requireContext(), ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_COMMIT_REPLAY
            }
            requireContext().startService(intent)
        }

        binding.btnPauseResume.setOnClickListener {
            val intent = Intent(requireContext(), ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_TOGGLE_PAUSE
            }
            requireContext().startService(intent)
        }

        binding.btnStopMonitor.setOnClickListener {
            hostActivity.stopAllMonitoring()
        }

        binding.btnRetryAutoMux.setOnClickListener {
            val raw = RecorderStateHolder.state.value.pendingRawVideo ?: return@setOnClickListener
            PlanACoordinator.autoMatchAndMux(requireContext().applicationContext, raw)
        }

        binding.btnPickSystemAudio.setOnClickListener {
            hostActivity.showSystemRecordingPickerDialog()
        }

        binding.btnPickManualFile.setOnClickListener {
            hostActivity.launchManualAudioPicker()
        }

        binding.btnSaveRawOnly.setOnClickListener {
            val raw = RecorderStateHolder.state.value.pendingRawVideo ?: return@setOnClickListener
            lifecycleScope.launch(Dispatchers.IO) {
                val uri = GallerySaver.saveVideoToGallery(
                    requireContext().applicationContext,
                    File(raw.filePath),
                    GallerySaver.generateFileName("RawScreen")
                )
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        requireContext(),
                        if (uri != null) {
                            tr("无声视频已保存到录像库与相册", "Silent video saved to Library & Gallery", "無聲影片已儲存到錄影庫與相簿")
                        } else {
                            tr("保存失败", "Save failed", "儲存失敗")
                        },
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun observeState() {
        viewLifecycleOwner.lifecycleScope.launch {
            RecorderStateHolder.state.collectLatest { state ->
                renderState(state)
            }
        }
    }

    private fun renderState(state: RecorderUiState) {
        if (_binding == null) return
        val ctx = requireContext()
        val sec = state.elapsedSec
        binding.tvRecordTimer.text = String.format("%02d:%02d", sec / 60, sec % 60)
        binding.tvStatus.text = if (!state.isRecording && !state.isMonitoring && state.statusMessage == "就绪") {
            getString(R.string.record_ready)
        } else {
            state.statusMessage
        }

        val selectedTrigger = AppSettings.getTriggerMode(ctx)
        val lockTriggerSwitch = state.isRecording || state.isMonitoring
        binding.btnTriggerManual.isEnabled = !lockTriggerSwitch
        binding.btnTriggerAuto.isEnabled = !lockTriggerSwitch
        binding.btnTriggerReplay.isEnabled = !lockTriggerSwitch

        when {
            state.isRecording -> {
                binding.btnPrimaryAction.text = if (state.isReplayBuffering && !state.isReplayCommitted) {
                    getString(R.string.record_stop_discard_replay)
                } else {
                    getString(R.string.record_stop)
                }
                binding.btnStopMonitor.visibility = if (state.isMonitoring) View.VISIBLE else View.GONE
            }
            state.isMonitoring -> {
                binding.btnPrimaryAction.text = getString(R.string.record_stop_monitor)
                binding.btnStopMonitor.visibility = View.GONE
            }
            else -> {
                binding.btnPrimaryAction.text = when (selectedTrigger) {
                    TriggerMode.MANUAL -> getString(R.string.record_start)
                    TriggerMode.AUTO_FULL -> getString(R.string.record_start_auto_monitor)
                    TriggerMode.REPLAY_BUFFER -> getString(R.string.record_start_replay_monitor, AppSettings.getReplayMinutes(ctx))
                }
                binding.btnStopMonitor.visibility = View.GONE
            }
        }

        val showCommitBtn = state.isRecording && state.isReplayBuffering && !state.isReplayCommitted
        binding.btnCommitReplay.visibility = if (showCommitBtn) View.VISIBLE else View.GONE
        if (showCommitBtn) {
            binding.btnCommitReplay.text = getString(R.string.record_commit_replay_btn, state.replayWindowMinutes)
        }

        val showPauseBtn = state.isRecording && (!state.isReplayBuffering || state.isReplayCommitted)
        binding.btnPauseResume.visibility = if (showPauseBtn) View.VISIBLE else View.GONE
        if (showPauseBtn) {
            binding.btnPauseResume.text = getString(if (state.isPaused) R.string.record_resume else R.string.record_pause)
        }

        if (state.isRecording && state.activeMode == RecordMode.PLAN_B_SHIZUKU_REALTIME) {
            binding.audioLevelBar.visibility = View.VISIBLE
            val pct = ((state.audioPeak / 20000f) * 100f).toInt().coerceIn(0, 100)
            binding.audioLevelBar.setProgressCompat(pct, true)
        } else {
            binding.audioLevelBar.visibility = View.GONE
        }

        val pending = state.pendingRawVideo
        if (pending != null && File(pending.filePath).exists()) {
            binding.cardPendingRaw.visibility = View.VISIBLE
            binding.tvPendingRawInfo.text = getString(R.string.record_raw_pending_info, pending.fileName, pending.durationMs / 1000)
            binding.btnRetryAutoMux.isEnabled = !state.isMuxing
            binding.btnPickSystemAudio.isEnabled = !state.isMuxing
            binding.btnPickManualFile.isEnabled = !state.isMuxing
        } else {
            binding.cardPendingRaw.visibility = View.GONE
        }
    }
}
