package com.callrecorder.screen.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import com.callrecorder.screen.R
import com.callrecorder.screen.databinding.FragmentMeBinding
import com.callrecorder.screen.guide.DeviceGuideActivity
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

/**
 * Dedicated "Me" tab hosting anonymous account identity, nickname management,
 * Sponsor Center entry, sponsorship history, splash preview, server URL, and app info.
 */
class MeFragment : Fragment() {

    private var _binding: FragmentMeBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupListeners()
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    fun refreshUi() {
        if (_binding == null) return
        val ctx = requireContext()
        val supporter = SponsorManager.getSupporterStatus(ctx)
        val deviceHash = SponsorManager.getAnonymousDeviceHash(ctx)
        val maskedDevice = "${deviceHash.take(6)}****${deviceHash.takeLast(6)}"
        val unlockedBadges = SponsorManager.MILESTONE_BADGES.count { supporter.totalAmountFen >= it.requiredFen }

        binding.tvMeAvatar.text = when {
            supporter.totalAmountFen >= 16000L -> "🌌"
            supporter.totalAmountFen >= 8000L -> "👑"
            supporter.totalAmountFen >= 4000L -> "☄️"
            supporter.totalAmountFen >= 2000L -> "🎇"
            supporter.totalAmountFen >= 1000L -> "☕"
            supporter.totalAmountFen >= 100L -> "🍬"
            else -> "🎙️"
        }

        val displayNick = if (supporter.nickname == "热心朋友") getString(R.string.common_default_nickname) else supporter.nickname
        val localizedLevel = localizedLevelTitle(supporter.celebrationLevel)
        binding.tvMeNickname.text = displayNick
        binding.tvMeHonorTag.text = getString(
            R.string.me_honor_summary,
            localizedLevel,
            SponsorManager.formatYuan(supporter.totalAmountFen),
            unlockedBadges,
            SponsorManager.MILESTONE_BADGES.size
        )
        binding.tvMeDeviceHash.text = "${getString(R.string.me_account_subtitle)} · ID $maskedDevice"

        val serverUrl = SponsorManager.getServerBaseUrl(ctx)
        val viewed = SponsorManager.getMonthlyViewCount(ctx)
        binding.tvMeSponsorStatus.text = if (supporter.isSupporter) {
            val expText = if (supporter.expiresAtSec == 0L) {
                getString(R.string.me_sponsor_forever)
            } else {
                val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                getString(R.string.me_sponsor_until, fmt.format(Date(supporter.expiresAtSec * 1000L)))
            }
            getString(R.string.me_sponsor_active_status, expText, SponsorManager.formatYuan(supporter.totalAmountFen))
        } else {
            val serverHint = if (serverUrl.isEmpty()) {
                getString(R.string.me_server_not_configured)
            } else {
                getString(R.string.me_server_connected, serverUrl)
            }
            getString(R.string.me_sponsor_free_status, viewed, SponsorConfig.DEFAULT_MONTHLY_CAP, serverHint)
        }

        binding.tvMeDeviceInfo.text = buildString {
            append("${getString(R.string.app_name)} v0.8.1\n")
            append("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        }
    }

    private fun localizedLevelTitle(level: Int): String = when {
        level <= 0 -> getString(R.string.sponsor_level_0)
        level == 1 -> getString(R.string.sponsor_level_1)
        level == 2 -> getString(R.string.sponsor_level_2)
        level == 3 -> getString(R.string.sponsor_level_3)
        level == 4 -> getString(R.string.sponsor_level_4)
        else -> getString(R.string.sponsor_level_5)
    }

    private fun setupListeners() {
        binding.btnMeEditNickname.setOnClickListener { showEditNicknameDialog() }

        binding.btnMeCopyDeviceId.setOnClickListener {
            val ctx = requireContext()
            val hash = SponsorManager.getAnonymousDeviceHash(ctx)
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("device_hash", hash))
            Toast.makeText(ctx, "已复制匿名设备标识：$hash", Toast.LENGTH_SHORT).show()
        }

        binding.btnMeOpenSponsorCenter.setOnClickListener {
            startActivity(Intent(requireContext(), SponsorActivity::class.java))
        }

        binding.btnMeHistory.setOnClickListener { showSponsorHistoryDialog() }

        binding.btnMePreviewSplash.setOnClickListener {
            SponsorSplashDialog.show(requireContext(), SponsorManager.defaultPreviewCard(), 1, isPreview = true)
        }

        binding.btnMeServerUrl.setOnClickListener {
            val ctx = requireContext()
            val input = EditText(ctx).apply {
                hint = "https://api.yourdomain.com"
                setText(SponsorManager.getServerBaseUrl(ctx))
            }
            MaterialAlertDialogBuilder(ctx)
                .setTitle(getString(R.string.me_dialog_server_title))
                .setMessage(getString(R.string.me_dialog_server_msg))
                .setView(input)
                .setPositiveButton(getString(R.string.common_save)) { _, _ ->
                    SponsorManager.setCustomServerBaseUrl(ctx, input.text.toString())
                    refreshUi()
                }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
        }

        binding.btnMeDeviceGuide.setOnClickListener {
            startActivity(Intent(requireContext(), DeviceGuideActivity::class.java))
        }
    }

    private fun showEditNicknameDialog() {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            hint = "输入你想在排行榜显示的昵称"
            setText(SponsorManager.getLocalNickname(ctx))
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(getString(R.string.me_dialog_nick_title))
            .setMessage(getString(R.string.me_dialog_nick_msg))
            .setView(input)
            .setPositiveButton(getString(R.string.common_save)) { _, _ ->
                val nick = input.text.toString().trim()
                if (nick.isEmpty()) return@setPositiveButton
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.updateNickname(ctx.applicationContext, nick)
                    withContext(Dispatchers.Main) {
                        res.onSuccess { saved ->
                            Toast.makeText(ctx, "昵称已更新为：$saved", Toast.LENGTH_SHORT).show()
                        }.onFailure { err ->
                            Toast.makeText(ctx, err.message ?: "已保存至本地", Toast.LENGTH_SHORT).show()
                        }
                        refreshUi()
                    }
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun showSponsorHistoryDialog() {
        val ctx = requireContext()
        val status = SponsorManager.getSupporterStatus(ctx)
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val records = SponsorManager.fetchSponsorHistory(ctx.applicationContext)
            withContext(Dispatchers.Main) {
                if (_binding == null) return@withContext
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                val msg = buildString {
                    append("当前累计赞助：${SponsorManager.formatYuan(status.totalAmountFen)}\n")
                    append("荣誉称号：${status.levelTitle}（Lv.${status.celebrationLevel}）\n\n")
                    if (records.isEmpty()) {
                        append("暂无赞助记录。\n本软件核心功能全部免费开源，每笔通过激活码录入的赞助都会记录在此。")
                    } else {
                        records.forEachIndexed { idx, rec ->
                            val dateStr = if (rec.timestampSec > 0L) fmt.format(Date(rec.timestampSec * 1000L)) else ""
                            append("${idx + 1}. $dateStr  +${SponsorManager.formatYuan(rec.amountFen)}")
                            if (rec.maskedCode.isNotEmpty()) append("  (${rec.maskedCode})")
                            append("\n")
                        }
                    }
                }
                MaterialAlertDialogBuilder(ctx)
                    .setTitle("📜 ${getString(R.string.me_history_btn)}")
                    .setMessage(msg.trim())
                    .setPositiveButton(getString(R.string.common_ok), null)
                    .show()
            }
        }
    }
}
