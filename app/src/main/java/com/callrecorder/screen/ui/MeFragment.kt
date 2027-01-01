package com.callrecorder.screen.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.callrecorder.screen.BuildConfig
import com.callrecorder.screen.R
import com.callrecorder.screen.databinding.FragmentMeBinding
import com.callrecorder.screen.guide.DeviceGuideActivity
import com.callrecorder.screen.i18n.tr
import com.callrecorder.screen.sponsor.AvatarHelper
import com.callrecorder.screen.sponsor.BoundDevice
import com.callrecorder.screen.sponsor.FeedbackStore
import com.callrecorder.screen.sponsor.SavedAccount
import com.callrecorder.screen.sponsor.SponsorActivity
import com.callrecorder.screen.sponsor.SponsorConfig
import com.callrecorder.screen.sponsor.SponsorManager
import com.callrecorder.screen.sponsor.SponsorSplashDialog
import com.callrecorder.screen.sponsor.UserAccountState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated "Me" tab hosting:
 * - User-ID Account registration (instant 30-day ad-free trial!) & login (username + password + optional recovery email)
 * - Multi-device management & Two-Phase Online Slot Migration (release on source phone -> claim on target phone)
 * - Cumulative lifetime device slots (every ¥10 = +1 permanent ad-free phone)
 * - Sponsor Center, history, splash preview, and server URL configuration
 */
class MeFragment : Fragment() {

    private var _binding: FragmentMeBinding? = null
    private val binding get() = _binding!!

    private var demoExpanded: Boolean = false
    private var aboutExpanded: Boolean = false
    private var lastLoadedAvatarUrl: String = ""

    private val pickAvatarLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null || _binding == null) return@registerForActivityResult
        val ctx = requireContext()
        Toast.makeText(ctx, tr("正在处理并上传头像…", "Uploading avatar…", "正在處理並上傳頭像…"), Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val jpeg = AvatarHelper.prepareSquareAvatarJpeg(ctx.applicationContext, uri)
            if (jpeg == null) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(ctx, ctx.tr("无法读取所选图片，请换一张重试", "Could not read image. Try another.", "無法讀取所選圖片，請換一張重試"), Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val res = SponsorManager.uploadAvatar(ctx.applicationContext, jpeg)
            withContext(Dispatchers.Main) {
                res.onSuccess {
                    lastLoadedAvatarUrl = ""
                    if (_binding != null) refreshUi()
                    Toast.makeText(ctx, ctx.tr("✅ 自定义头像已更新！", "✅ Avatar updated!", "✅ 自訂頭像已更新！"), Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(ctx, err.message ?: ctx.tr("头像上传失败", "Avatar upload failed", "頭像上傳失敗"), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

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
        syncAccountSilently()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun syncAccountSilently() {
        val ctx = context ?: return
        if (!SponsorManager.isLoggedIn(ctx) || SponsorManager.getServerBaseUrl(ctx).isEmpty()) return
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            SponsorManager.fetchMeAndSync(ctx.applicationContext)
            withContext(Dispatchers.Main) {
                if (_binding != null) refreshUi()
            }
        }
    }

    fun refreshUi() {
        if (_binding == null) return
        val ctx = requireContext()
        val loggedIn = SponsorManager.isLoggedIn(ctx)
        val acct = SponsorManager.getCachedAccount(ctx)
        val supporter = SponsorManager.getSupporterStatus(ctx)
        val unlockedBadges = SponsorManager.MILESTONE_BADGES.count { supporter.totalAmountFen >= it.requiredFen }

        binding.tvMeAvatar.text = when {
            supporter.totalAmountFen >= 16000L -> "🌌"
            supporter.totalAmountFen >= 8000L -> "👑"
            supporter.totalAmountFen >= 4000L -> "☄️"
            supporter.totalAmountFen >= 2000L -> "🎇"
            supporter.totalAmountFen >= 1000L -> "☕"
            supporter.totalAmountFen >= 100L -> "🍬"
            loggedIn -> "🎉"
            else -> "🎙️"
        }

        val canCustomAvatar = loggedIn && acct != null && acct.totalAmountFen > 0L
        binding.tvMeAvatarEditBadge.visibility = if (canCustomAvatar) View.VISIBLE else View.GONE
        val avatarUrl = if (loggedIn) (acct?.avatarUrl ?: "") else ""
        if (avatarUrl.isNotBlank()) {
            if (avatarUrl != lastLoadedAvatarUrl || binding.ivMeAvatar.visibility != View.VISIBLE) {
                lastLoadedAvatarUrl = avatarUrl
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val bmp = AvatarHelper.loadCircularAvatar(ctx.applicationContext, avatarUrl)
                    withContext(Dispatchers.Main) {
                        if (_binding != null && bmp != null && SponsorManager.getCachedAccount(ctx)?.avatarUrl == avatarUrl) {
                            binding.ivMeAvatar.setImageBitmap(bmp)
                            binding.ivMeAvatar.visibility = View.VISIBLE
                            binding.tvMeAvatar.visibility = View.GONE
                        }
                    }
                }
            }
        } else {
            lastLoadedAvatarUrl = ""
            binding.ivMeAvatar.visibility = View.GONE
            binding.tvMeAvatar.visibility = View.VISIBLE
        }

        if (loggedIn && acct != null) {
            binding.layoutMeLoggedOutBtns.visibility = View.GONE
            binding.layoutMeLoggedInBtns.visibility = View.VISIBLE
            binding.cardMeDevices.visibility = View.VISIBLE

            binding.tvMeNickname.text = "${acct.nickname} (@${acct.username})"
            binding.tvMeHonorTag.text = tr(
                "${localizedLevelTitle(acct.celebrationLevel)} · ${SponsorManager.formatYuan(acct.totalAmountFen)} · 永久 ${acct.lifetimeSlotsTotal} 台",
                "${localizedLevelTitle(acct.celebrationLevel)} · ${SponsorManager.formatYuan(acct.totalAmountFen)} · ${acct.lifetimeSlotsTotal} lifetime",
                "${localizedLevelTitle(acct.celebrationLevel)} · ${SponsorManager.formatYuan(acct.totalAmountFen)} · 永久 ${acct.lifetimeSlotsTotal} 台"
            )
            binding.tvMeAccountMeta.text = when {
                acct.email.isNotBlank() && acct.emailVerified -> tr(
                    "UID #${acct.userId} · ${acct.email} · 已验证",
                    "UID #${acct.userId} · ${acct.email} · Verified",
                    "UID #${acct.userId} · ${acct.email} · 已驗證"
                )
                acct.email.isNotBlank() -> tr(
                    "UID #${acct.userId} · ${acct.email} · 未验证",
                    "UID #${acct.userId} · ${acct.email} · Unverified",
                    "UID #${acct.userId} · ${acct.email} · 未驗證"
                )
                else -> tr(
                    "UID #${acct.userId} · 未绑定邮箱",
                    "UID #${acct.userId} · No email",
                    "UID #${acct.userId} · 未綁定信箱"
                )
            }
            binding.btnMeVerifyEmailPrompt.visibility = if (acct.needEmailVerifyPrompt) View.VISIBLE else View.GONE
            binding.btnMeVerifyEmailPrompt.text = if (acct.email.isBlank()) {
                tr("🛡️ 已赞助账号 · 绑定并验证找回邮箱", "🛡️ Sponsored Account · Bind & Verify Email", "🛡️ 已贊助帳號 · 綁定並驗證找回信箱")
            } else {
                tr("🛡️ 已赞助账号 · 验证找回邮箱", "🛡️ Sponsored Account · Verify Recovery Email", "🛡️ 已贊助帳號 · 驗證找回信箱")
            }

            renderDeviceCard(acct)
        } else {
            binding.layoutMeLoggedOutBtns.visibility = View.VISIBLE
            binding.layoutMeLoggedInBtns.visibility = View.GONE
            binding.btnMeVerifyEmailPrompt.visibility = View.GONE
            binding.cardMeDevices.visibility = View.GONE

            binding.tvMeNickname.text = tr("未登录", "Not Signed In", "未登入")
            binding.tvMeHonorTag.text = tr(
                "注册即送 30 天免打扰 · 跨手机同步权益",
                "Register for 30 days ad-free · Sync across phones",
                "註冊即送 30 天免打擾 · 跨裝置同步權益"
            )
            binding.tvMeAccountMeta.text = tr(
                "不登录也可免费使用全部功能",
                "All features are free without signing in",
                "不登入也可免費使用全部功能"
            )
        }

        val savedAccounts = SponsorManager.getSavedAccounts(ctx)
        binding.btnMeQuickSwitchGuest.visibility = if (!loggedIn && savedAccounts.isNotEmpty()) View.VISIBLE else View.GONE
        binding.btnMeServerUrl.visibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE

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
            val serverHint = if (BuildConfig.DEBUG) {
                val customUrl = SponsorManager.getCustomServerBaseUrl(ctx)
                when {
                    customUrl.isNotEmpty() -> tr("手动调试后端：$customUrl", "Debug server: $customUrl", "手動除錯後端：$customUrl")
                    serverUrl.isNotEmpty() -> tr("自动寻址后端：$serverUrl", "Auto server: $serverUrl", "自動尋址後端：$serverUrl")
                    else -> getString(R.string.me_server_not_configured)
                }
            } else {
                tr("云端服务已连接", "Cloud connected", "雲端服務已連線")
            }
            getString(R.string.me_sponsor_free_status, viewed, SponsorConfig.DEFAULT_MONTHLY_CAP, serverHint)
        }

        val verName = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull() ?: "1.3.0"
        val draftCount = FeedbackStore.getDraftCount(ctx)
        binding.btnMeFeedback.text = if (draftCount > 0) {
            getString(R.string.me_feedback_btn_with_drafts, draftCount)
        } else {
            getString(R.string.me_feedback_btn)
        }
        binding.tvMeAboutCollapsedSummary.text = tr(
            "v$verName · 免费开源 · 设备与向导",
            "v$verName · Open Source · Device & Guide",
            "v$verName · 免費開源 · 裝置與精靈"
        )
        binding.tvMeDeviceInfo.text = buildString {
            append("${getString(R.string.app_name)} v$verName\n")
            append("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        }
        applyFoldState()
    }

    private fun applyFoldState() {
        binding.bodyMeDemo.visibility = if (demoExpanded) View.VISIBLE else View.GONE
        binding.tvMeDemoExpandArrow.text = getString(if (demoExpanded) R.string.common_collapse else R.string.common_expand)

        binding.bodyMeAbout.visibility = if (aboutExpanded) View.VISIBLE else View.GONE
        binding.tvMeAboutExpandArrow.text = getString(if (aboutExpanded) R.string.common_collapse else R.string.common_expand)
    }

    private fun renderDeviceCard(acct: UserAccountState) {
        val ctx = requireContext()
        val nowSec = System.currentTimeMillis() / 1000L
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val timedDesc = if (acct.tempExpiresAtSec > nowSec) {
            val remainDays = ((acct.tempExpiresAtSec - nowSec) / 86400L).coerceAtLeast(1L)
            tr(
                "限时：至 ${fmt.format(Date(acct.tempExpiresAtSec * 1000L))} · 剩 $remainDays 天",
                "Timed: until ${fmt.format(Date(acct.tempExpiresAtSec * 1000L))} (${remainDays}d left)",
                "限時：至 ${fmt.format(Date(acct.tempExpiresAtSec * 1000L))} · 剩 $remainDays 天"
            )
        } else {
            tr("限时：无", "Timed: None", "限時：無")
        }
        val curSlotLabel = when (acct.currentDeviceSlot) {
            "LIFETIME" -> tr("✅ 本机：永久免打扰", "✅ This phone: Lifetime Ad-Free", "✅ 本機：永久免打擾")
            "TIMED" -> tr("⏳ 本机：限时免打扰", "⏳ This phone: Timed Ad-Free", "⏳ 本機：限時免打擾")
            else -> tr("⚪ 本机：未分配名额", "⚪ This phone: No slot assigned", "⚪ 本機：未分配名額")
        }

        binding.tvMeSlotSummary.text = buildString {
            append("$curSlotLabel\n")
            append(
                tr(
                    "永久名额：${acct.lifetimeSlotsUsed} / ${acct.lifetimeSlotsTotal} 台 · 空闲 ${acct.lifetimeSlotsAvailable} 台\n",
                    "Lifetime slots: ${acct.lifetimeSlotsUsed}/${acct.lifetimeSlotsTotal} used · ${acct.lifetimeSlotsAvailable} free\n",
                    "永久名額：${acct.lifetimeSlotsUsed} / ${acct.lifetimeSlotsTotal} 台 · 空閒 ${acct.lifetimeSlotsAvailable} 台\n"
                )
            )
            append(timedDesc)
        }

        val canRelease = acct.currentDeviceSlot == "LIFETIME" || acct.currentDeviceSlot == "TIMED"
        val canClaim = (acct.currentDeviceSlot == "NONE" && (acct.lifetimeSlotsAvailable > 0 || acct.timedSlotAvailable)) ||
            (acct.currentDeviceSlot == "TIMED" && acct.lifetimeSlotsAvailable > 0)

        binding.btnMeReleaseSlot.visibility = if (canRelease) View.VISIBLE else View.GONE
        binding.btnMeClaimSlot.visibility = if (canClaim) View.VISIBLE else View.GONE
        if (canClaim) {
            binding.btnMeClaimSlot.text = if (acct.lifetimeSlotsAvailable > 0) {
                tr("✨ 迁入永久名额", "✨ Claim Lifetime Slot", "✨ 遷入永久名額")
            } else {
                tr("✨ 迁入限时权益", "✨ Claim Timed Slot", "✨ 遷入限時權益")
            }
        }

        val container = binding.containerBoundDevices
        container.removeAllViews()
        val d = resources.displayMetrics.density
        acct.devices.forEach { dev ->
            container.addView(buildDeviceRow(ctx, dev, d))
        }
    }

    private fun buildDeviceRow(ctx: android.content.Context, dev: BoundDevice, d: Float): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (7 * d).toInt(), 0, (7 * d).toInt())
        }
        val slotBadge = when (dev.slotType) {
            "LIFETIME" -> ctx.tr("永久生效", "Lifetime", "永久生效")
            "TIMED" -> ctx.tr("限时生效", "Timed", "限時生效")
            else -> ctx.tr("未分配", "Unassigned", "未分配")
        }
        val prefix = if (dev.isCurrent) ctx.tr("📱[本机] ", "📱[This] ", "📱[本機] ") else "📱 "
        val title = TextView(ctx).apply {
            text = "$prefix${dev.deviceName}\nID ${dev.maskedDeviceId} · $slotBadge"
            textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(title)

        if (!dev.isCurrent && dev.slotType != "NONE") {
            val btnForce = TextView(ctx).apply {
                text = ctx.tr("旧机丢失?", "Lost phone?", "舊機遺失?")
                textSize = 11.5f
                setTextColor(0xFFD97706.toInt())
                setPadding((8 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
                setOnClickListener { confirmForceRelease(dev) }
            }
            row.addView(btnForce)
        }
        return row
    }

    private fun setupListeners() {
        binding.headerMeDemo.setOnClickListener {
            demoExpanded = !demoExpanded
            applyFoldState()
        }
        binding.btnMeEnterDemoMode.setOnClickListener {
            startActivity(DemoTutorialActivity.createIntent(requireContext()))
        }
        binding.headerMeAbout.setOnClickListener {
            aboutExpanded = !aboutExpanded
            applyFoldState()
        }

        binding.btnMeRegister.setOnClickListener { showRegisterDialog() }
        binding.btnMeLogin.setOnClickListener { showLoginDialog(prefillLast = true) }
        binding.btnMeQuickSwitchGuest.setOnClickListener { showSwitchAccountDialog() }
        binding.btnMeSwitchAccount.setOnClickListener { showSwitchAccountDialog() }

        binding.btnMeLogout.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(tr("退出登录？", "Sign Out?", "確定登出？"))
                .setMessage(
                    tr(
                        "如需将权益迁给新手机，请先点「迁出本机」再退出。",
                        "To move your slot to a new phone, tap Release Slot before signing out.",
                        "如需將權益遷給新手機，請先點「遷出本機」再登出。"
                    )
                )
                .setPositiveButton(tr("退出", "Sign Out", "登出")) { _, _ ->
                    SponsorManager.logout(requireContext())
                    refreshUi()
                }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
        }

        binding.layoutMeAvatarWrap.setOnClickListener { onAvatarClicked() }
        binding.btnMeEditNickname.setOnClickListener { showEditNicknameDialog() }
        binding.btnMeEditEmail.setOnClickListener { showEditEmailDialog() }
        binding.btnMeVerifyEmailPrompt.setOnClickListener { showEditEmailDialog() }

        binding.btnMeSyncDevices.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                val res = SponsorManager.fetchMeAndSync(requireContext().applicationContext)
                withContext(Dispatchers.Main) {
                    res.onSuccess {
                        refreshUi()
                        Toast.makeText(
                            requireContext(),
                            tr("已同步最新设备与名额状态", "Devices & slots synced", "已同步最新裝置與名額狀態"),
                            Toast.LENGTH_SHORT
                        ).show()
                    }.onFailure { err ->
                        Toast.makeText(
                            requireContext(),
                            err.message ?: tr("同步失败", "Sync failed", "同步失敗"),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        binding.btnMeReleaseSlot.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(tr("迁出本机权益？", "Release This Phone's Slot?", "遷出本機權益？"))
                .setMessage(
                    tr(
                        "释放本机免打扰名额后，可在新手机登录同一账号点「迁入本机」，剩余有效期完整保留。",
                        "After releasing this slot, sign in on your new phone and tap Claim Slot. Remaining time is preserved.",
                        "釋放本機免打擾名額後，可在新手機登入同一帳號點「遷入本機」，剩餘效期完整保留。"
                    )
                )
                .setPositiveButton(tr("迁出", "Release", "遷出")) { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                        val res = SponsorManager.releaseCurrentDeviceSlot(requireContext().applicationContext)
                        withContext(Dispatchers.Main) {
                            res.onSuccess {
                                refreshUi()
                                Toast.makeText(
                                    requireContext(),
                                    tr(
                                        "✅ 本机权益已联网释出，请到目标手机点击「迁入免打扰到本机」",
                                        "✅ Slot released! Tap Claim Slot on your new phone.",
                                        "✅ 本機權益已釋出，請在新手機點擊「遷入本機」"
                                    ),
                                    Toast.LENGTH_LONG
                                ).show()
                            }.onFailure { err ->
                                Toast.makeText(
                                    requireContext(),
                                    err.message ?: tr("迁出失败", "Release failed", "遷出失敗"),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
        }

        binding.btnMeClaimSlot.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                val res = SponsorManager.claimSlotForCurrentDevice(requireContext().applicationContext)
                withContext(Dispatchers.Main) {
                    res.onSuccess { state ->
                        refreshUi()
                        val label = if (state.currentDeviceSlot == "LIFETIME") {
                            tr("永久免打扰", "Lifetime Ad-Free", "永久免打擾")
                        } else {
                            tr("限时免打扰", "Timed Ad-Free", "限時免打擾")
                        }
                        Toast.makeText(
                            requireContext(),
                            tr("🎉 已成功将「$label」迁入到本机！", "🎉 Claimed $label on this phone!", "🎉 已成功將「$label」遷入本機！"),
                            Toast.LENGTH_LONG
                        ).show()
                    }.onFailure { err ->
                        Toast.makeText(
                            requireContext(),
                            err.message ?: tr("迁入失败", "Claim failed", "遷入失敗"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }

        binding.btnMeOpenSponsorCenter.setOnClickListener {
            startActivity(Intent(requireContext(), SponsorActivity::class.java))
        }

        binding.btnMeHistory.setOnClickListener { showSponsorHistoryDialog() }

        binding.btnMePreviewSplash.setOnClickListener {
            SponsorSplashDialog.show(requireContext(), SponsorManager.defaultPreviewCard(requireContext()), 1, isPreview = true)
        }

        binding.btnMeFeedback.setOnClickListener {
            startActivity(FeedbackActivity.createIntent(requireContext()))
        }

        binding.btnMeServerUrl.setOnClickListener {
            val ctx = requireContext()
            val customNow = SponsorManager.getCustomServerBaseUrl(ctx)
            val activeNow = SponsorManager.getServerBaseUrl(ctx)
            val input = EditText(ctx).apply {
                hint = ctx.tr(
                    "留空即自动连接官方节点（也可填本地调试地址）",
                    "Leave blank for official auto-discovery",
                    "留空即自動連線官方節點（也可填本機除錯位址）"
                )
                setText(customNow)
            }
            val activeLabel = activeNow.ifEmpty { ctx.tr("自动探测中", "Auto-detecting", "自動偵測中") }
            MaterialAlertDialogBuilder(ctx)
                .setTitle(getString(R.string.me_dialog_server_title))
                .setMessage(
                    ctx.tr(
                        "当前生效节点：$activeLabel\n\n" +
                            "留空保存将按优先级自动连接官方后端（直连节点 → 正式 HTTPS 域名 → GitHub 加密验签配置兜底）；" +
                            "仅本地联调或自建后端时才需手动填写地址。",
                        "Active endpoint: $activeLabel\n\n" +
                            "Leave blank to auto-connect to official servers. Only set a custom URL for local debugging.",
                        "目前生效節點：$activeLabel\n\n" +
                            "留空儲存將按優先順序自動連線官方後端；僅本機聯調或自建後端時才需手動填寫位址。"
                    )
                )
                .setView(input)
                .setPositiveButton(getString(R.string.common_save)) { _, _ ->
                    SponsorManager.setCustomServerBaseUrl(ctx, input.text.toString())
                    refreshUi()
                    syncAccountSilently()
                }
                .setNeutralButton(ctx.tr("恢复自动发现", "Reset to Auto", "恢復自動偵測")) { _, _ ->
                    SponsorManager.setCustomServerBaseUrl(ctx, "")
                    refreshUi()
                    viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                        val resolved = com.callrecorder.screen.sponsor.EndpointResolver.resolveActiveEndpoint(ctx.applicationContext, forceRefresh = true)
                        withContext(Dispatchers.Main) {
                            refreshUi()
                            Toast.makeText(
                                ctx,
                                ctx.tr("已恢复自动寻址：$resolved", "Auto-discovery restored: $resolved", "已恢復自動尋址：$resolved"),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    syncAccountSilently()
                }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
        }

        binding.btnMeDeviceGuide.setOnClickListener {
            startActivity(Intent(requireContext(), DeviceGuideActivity::class.java))
        }
    }

    private fun confirmForceRelease(dev: BoundDevice) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(tr("紧急强制迁出（旧机丢失/损坏专用）", "Emergency Force Release", "緊急強制遷出（舊機遺失／損壞專用）"))
            .setMessage(
                tr(
                    "正常换机建议在旧手机联网点「迁出本机权益」（无次数限制）。\n\n如果「${dev.deviceName}」已丢失或无法开机，可使用紧急强制迁出释放其名额（为防断网双开，该功能每 30 天仅限使用 1 次）。确认强制迁出吗？",
                    "For normal upgrades, release the slot directly on your old phone (unlimited).\n\nIf \"${dev.deviceName}\" is lost or broken, you can force-release its slot (limited to once every 30 days). Continue?",
                    "正常換機建議在舊手機連線點「遷出本機」（無次數限制）。\n\n如果「${dev.deviceName}」已遺失或無法開機，可使用緊急強制遷出釋放其名額（每 30 天限用 1 次）。確定強制遷出嗎？"
                )
            )
            .setPositiveButton(tr("强制迁出", "Force Release", "強制遷出")) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.forceReleaseDeviceSlot(requireContext().applicationContext, dev.deviceHash)
                    withContext(Dispatchers.Main) {
                        res.onSuccess {
                            refreshUi()
                            Toast.makeText(
                                requireContext(),
                                tr(
                                    "✅ 已强制释放旧机名额，现在可点「迁入免打扰到本机」",
                                    "✅ Old device slot released! Tap Claim Slot now.",
                                    "✅ 已強制釋放舊機名額，現在可點「遷入本機」"
                                ),
                                Toast.LENGTH_LONG
                            ).show()
                        }.onFailure { err ->
                            Toast.makeText(
                                requireContext(),
                                err.message ?: tr("操作失败", "Operation failed", "操作失敗"),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun showRegisterDialog() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val etUser = EditText(ctx).apply {
            hint = ctx.tr("用户名 · 3~24 位", "Username (3–24 chars)", "使用者名稱 · 3~24 位")
            isSingleLine = true
        }
        val etPass = EditText(ctx).apply {
            hint = ctx.tr("密码 · 8~64 位，含字母和数字", "Password (8–64 chars, letters & numbers)", "密碼 · 8~64 位，含字母與數字")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val etPassConfirm = EditText(ctx).apply {
            hint = ctx.tr("确认密码 · 再次输入", "Confirm password", "確認密碼 · 再次輸入")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val etEmail = EditText(ctx).apply {
            hint = ctx.tr("找回邮箱 · 选填（忘记账号密码时使用）", "Recovery email (optional)", "找回信箱 · 選填（忘記帳密時使用）")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val tvRuleHint = TextView(ctx).apply {
            text = ctx.tr(
                "密码要求：8~64 位，须同时包含字母和数字，不含空格。",
                "Password: 8–64 chars with letters & numbers, no spaces.",
                "密碼規則：8~64 位，須同時包含字母與數字，不含空格。"
            )
            textSize = 11.5f
            alpha = 0.72f
            setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
        }
        val cbRemember = CheckBox(ctx).apply {
            text = ctx.tr("记住账号和密码", "Remember credentials", "記住帳號與密碼")
            textSize = 12.5f
            isChecked = SponsorManager.getRememberPasswordDefault(ctx)
        }
        layout.addView(etUser)
        layout.addView(etPass)
        layout.addView(etPassConfirm)
        layout.addView(tvRuleHint)
        layout.addView(etEmail)
        layout.addView(cbRemember)

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(ctx.tr("注册账号", "Create Account", "註冊帳號"))
            .setMessage(
                ctx.tr(
                    "免手机号注册，首台设备立送 30 天免打扰。",
                    "No phone number needed. Get 30 days ad-free on your first device.",
                    "免手機號註冊，首台裝置立送 30 天免打擾。"
                )
            )
            .setView(layout)
            .setPositiveButton(ctx.tr("注册", "Register", "註冊"), null)
            .setNegativeButton(getString(R.string.common_cancel), null)
            .create()

        dialog.setOnShowListener {
            val btnOk = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnOk.setOnClickListener {
                val u = etUser.text.toString().trim()
                val p = etPass.text.toString()
                val p2 = etPassConfirm.text.toString()
                val em = etEmail.text.toString().trim().ifEmpty { null }
                val remember = cbRemember.isChecked
                SponsorManager.setRememberPasswordDefault(ctx, remember)

                if (u.length < 3 || u.length > 24 || u.any { it.isWhitespace() }) {
                    Toast.makeText(
                        ctx,
                        ctx.tr("用户名需为 3~24 位且不能包含空格", "Username must be 3–24 chars with no spaces", "使用者名稱需為 3~24 位且不含空格"),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                val pwErr = SponsorManager.validatePasswordStrength(ctx, p)
                if (pwErr != null) {
                    Toast.makeText(ctx, pwErr, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (p != p2) {
                    Toast.makeText(
                        ctx,
                        ctx.tr("两次输入的密码不一致", "Passwords do not match", "兩次輸入的密碼不一致"),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                btnOk.isEnabled = false
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.register(ctx.applicationContext, u, p, em)
                    withContext(Dispatchers.Main) {
                        btnOk.isEnabled = true
                        res.onSuccess { state ->
                            if (remember) {
                                SponsorManager.saveAccountCredential(ctx.applicationContext, state.username, p, state.nickname)
                            }
                            dialog.dismiss()
                            if (_binding != null) refreshUi()
                            val msg = if (state.bonusGranted) {
                                ctx.tr(
                                    "🎉 注册成功！已赠送 ${state.bonusDays} 天免打扰到本机！",
                                    "🎉 Registered! ${state.bonusDays} days ad-free activated!",
                                    "🎉 註冊成功！已贈送 ${state.bonusDays} 天免打擾至本機！"
                                )
                            } else {
                                ctx.tr("✅ 注册并登录成功！", "✅ Account created & signed in!", "✅ 註冊並登入成功！")
                            }
                            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                        }.onFailure { err ->
                            Toast.makeText(ctx, err.message ?: ctx.tr("注册失败", "Registration failed", "註冊失敗"), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showLoginDialog(prefillLast: Boolean = true, prefillUsername: String? = null) {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }

        val saved = SponsorManager.getSavedAccounts(ctx)
        val etUser = EditText(ctx).apply {
            hint = ctx.tr("用户名", "Username", "使用者名稱")
            isSingleLine = true
        }
        val etPass = EditText(ctx).apply {
            hint = ctx.tr("密码", "Password", "密碼")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val cbRemember = CheckBox(ctx).apply {
            text = ctx.tr("记住账号和密码", "Remember credentials", "記住帳號與密碼")
            textSize = 12.5f
            isChecked = SponsorManager.getRememberPasswordDefault(ctx)
        }

        if (saved.isNotEmpty()) {
            val lbl = TextView(ctx).apply {
                text = ctx.tr("已保存账号：", "Saved accounts:", "已儲存帳號：")
                textSize = 11.5f
                alpha = 0.72f
            }
            val chipRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
            }
            saved.forEach { acc ->
                val chip = TextView(ctx).apply {
                    text = if (acc.nickname.isNotBlank() && acc.nickname != acc.username) {
                        "${acc.nickname} (@${acc.username})"
                    } else {
                        "@${acc.username}"
                    }
                    textSize = 12f
                    setTextColor(Color.parseColor("#047857"))
                    setPadding((10 * d).toInt(), (5 * d).toInt(), (10 * d).toInt(), (5 * d).toInt())
                    background = GradientDrawable().apply {
                        setColor(Color.argb(30, 16, 185, 129))
                        cornerRadius = 16 * d
                        setStroke((1 * d).toInt(), Color.argb(120, 16, 185, 129))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = (6 * d).toInt() }
                    setOnClickListener {
                        etUser.setText(acc.username)
                        etPass.setText(acc.password)
                        cbRemember.isChecked = true
                    }
                }
                chipRow.addView(chip)
            }
            val hsv = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(chipRow)
            }
            layout.addView(lbl)
            layout.addView(hsv)

            if (!prefillUsername.isNullOrBlank()) {
                etUser.setText(prefillUsername)
            } else if (prefillLast) {
                etUser.setText(saved.first().username)
                etPass.setText(saved.first().password)
            }
        } else if (!prefillUsername.isNullOrBlank()) {
            etUser.setText(prefillUsername)
        }

        layout.addView(etUser)
        layout.addView(etPass)
        layout.addView(cbRemember)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(ctx.tr("登录账号", "Sign In", "登入帳號"))
            .setView(layout)
            .setPositiveButton(ctx.tr("登录", "Sign In", "登入")) { _, _ ->
                val u = etUser.text.toString().trim()
                val p = etPass.text.toString()
                val remember = cbRemember.isChecked
                SponsorManager.setRememberPasswordDefault(ctx, remember)
                if (u.isEmpty() || p.isEmpty()) return@setPositiveButton
                performLogin(u, p, remember)
            }
            .setNeutralButton(ctx.tr("忘记账号/密码", "Forgot Password", "忘記帳號／密碼")) { _, _ ->
                showAccountRecoveryDialog()
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun performLogin(username: String, password: String, remember: Boolean, switchToast: Boolean = false) {
        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val res = SponsorManager.login(ctx.applicationContext, username, password)
            withContext(Dispatchers.Main) {
                res.onSuccess { state ->
                    if (remember) {
                        SponsorManager.saveAccountCredential(ctx.applicationContext, state.username, password, state.nickname)
                    }
                    if (_binding != null) refreshUi()
                    val msg = if (switchToast) {
                        ctx.tr(
                            "✅ 已切换至账号 ${state.nickname} (@${state.username})",
                            "✅ Switched to ${state.nickname} (@${state.username})",
                            "✅ 已切換至帳號 ${state.nickname} (@${state.username})"
                        )
                    } else {
                        ctx.tr(
                            "✅ 登录成功，已同步账号与设备列表",
                            "✅ Signed in and synced",
                            "✅ 登入成功，已同步帳號與裝置列表"
                        )
                    }
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(ctx, err.message ?: ctx.tr("登录失败", "Sign in failed", "登入失敗"), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showSwitchAccountDialog() {
        val ctx = requireContext()
        val saved = SponsorManager.getSavedAccounts(ctx)
        val currentUser = SponsorManager.getCachedAccount(ctx)?.username?.takeIf { SponsorManager.isLoggedIn(ctx) }

        if (saved.isEmpty()) {
            showLoginDialog(prefillLast = false)
            return
        }

        val labels = saved.map { acc ->
            val display = if (acc.nickname.isNotBlank() && acc.nickname != acc.username) {
                "${acc.nickname} (@${acc.username})"
            } else {
                "@${acc.username}"
            }
            if (currentUser != null && acc.username.equals(currentUser, ignoreCase = true)) {
                ctx.tr("✅ $display（当前登录）", "✅ $display (Current)", "✅ $display（目前登入）")
            } else {
                "👤 $display"
            }
        }.toTypedArray()

        MaterialAlertDialogBuilder(ctx)
            .setTitle(ctx.tr("切换账号", "Switch Account", "切換帳號"))
            .setItems(labels) { _, which ->
                val picked: SavedAccount = saved[which]
                if (currentUser != null && picked.username.equals(currentUser, ignoreCase = true)) {
                    Toast.makeText(ctx, ctx.tr("当前已是该账号", "Already signed in to this account", "目前已是此帳號"), Toast.LENGTH_SHORT).show()
                    return@setItems
                }
                Toast.makeText(ctx, ctx.tr("正在切换至 @${picked.username}…", "Switching to @${picked.username}…", "正在切換至 @${picked.username}…"), Toast.LENGTH_SHORT).show()
                performLogin(picked.username, picked.password, remember = true, switchToast = true)
            }
            .setPositiveButton(ctx.tr("登录其他", "Other Account", "登入其他")) { _, _ -> showLoginDialog(prefillLast = false) }
            .setNeutralButton(ctx.tr("管理", "Manage", "管理")) { _, _ -> showManageSavedAccountsDialog() }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun showManageSavedAccountsDialog() {
        val ctx = requireContext()
        val saved = SponsorManager.getSavedAccounts(ctx)
        if (saved.isEmpty()) {
            Toast.makeText(ctx, ctx.tr("暂无已保存的账号密码", "No saved accounts", "尚無已儲存的帳號密碼"), Toast.LENGTH_SHORT).show()
            return
        }
        val labels = saved.map {
            ctx.tr(
                "🗑️ 移除 @${it.username}${if (it.nickname.isNotBlank()) "（${it.nickname}）" else ""}",
                "🗑️ Remove @${it.username}${if (it.nickname.isNotBlank()) " (${it.nickname})" else ""}",
                "🗑️ 移除 @${it.username}${if (it.nickname.isNotBlank()) "（${it.nickname}）" else ""}"
            )
        }.toTypedArray()
        MaterialAlertDialogBuilder(ctx)
            .setTitle(ctx.tr("移除已保存账号", "Remove Saved Account", "移除已儲存帳號"))
            .setItems(labels) { _, which ->
                val target = saved[which]
                SponsorManager.removeSavedAccount(ctx, target.username)
                refreshUi()
                Toast.makeText(
                    ctx,
                    ctx.tr(
                        "已移除 @${target.username} 的本地记住密码",
                        "Removed saved credentials for @${target.username}",
                        "已移除 @${target.username} 的本機記住密碼"
                    ),
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(ctx.tr("关闭", "Close", "關閉"), null)
            .show()
    }

    private fun showAccountRecoveryDialog() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val etEmail = EditText(ctx).apply {
            hint = ctx.tr("绑定的找回邮箱", "Recovery email", "綁定的找回信箱")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val codeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val etCode = EditText(ctx).apply {
            hint = ctx.tr("6 位邮箱验证码", "6-digit code", "6 位信箱驗證碼")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSend = Button(ctx).apply {
            text = ctx.tr("发验证码", "Send Code", "發驗證碼")
            textSize = 12f
        }
        codeRow.addView(etCode)
        codeRow.addView(btnSend)

        val etNewPass = EditText(ctx).apply {
            hint = ctx.tr("新密码 · 8~64 位，含字母和数字", "New password (8–64 chars)", "新密碼 · 8~64 位，含字母與數字")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val etConfirmPass = EditText(ctx).apply {
            hint = ctx.tr("确认新密码", "Confirm new password", "確認新密碼")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val etOptUser = EditText(ctx).apply {
            hint = ctx.tr("用户名 · 同邮箱多账号时选填", "Username (optional if multiple)", "使用者名稱 · 同信箱多帳號時選填")
            isSingleLine = true
        }
        val tvAppeal = TextView(ctx).apply {
            text = ctx.tr("原邮箱已不可用？查看账号申诉指引 ›", "Lost access to email? Account appeal guide ›", "原信箱已無法使用？檢視帳號申訴指引 ›")
            textSize = 12f
            setTextColor(0xFFD97706.toInt())
            setPadding(0, (10 * d).toInt(), 0, (4 * d).toInt())
            setOnClickListener {
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val pub = SponsorManager.fetchPublicConfig(ctx.applicationContext)
                    withContext(Dispatchers.Main) {
                        showAccountAppealDialog(pub.appealEmail, "")
                    }
                }
            }
        }
        layout.addView(etEmail)
        layout.addView(codeRow)
        layout.addView(etNewPass)
        layout.addView(etConfirmPass)
        layout.addView(etOptUser)
        layout.addView(tvAppeal)

        btnSend.setOnClickListener {
            val email = etEmail.text.toString().trim()
            if (!email.contains("@")) {
                Toast.makeText(ctx, ctx.tr("请输入有效的邮箱地址", "Enter a valid email address", "請輸入有效的信箱地址"), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnSend.isEnabled = false
            btnSend.text = ctx.tr("发送中…", "Sending…", "傳送中…")
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                val res = SponsorManager.sendRecoveryCode(ctx.applicationContext, email)
                withContext(Dispatchers.Main) {
                    btnSend.isEnabled = true
                    btnSend.text = ctx.tr("重新发送", "Resend", "重新傳送")
                    res.onSuccess { msg ->
                        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                    }.onFailure { err ->
                        Toast.makeText(ctx, err.message ?: ctx.tr("发送失败", "Failed to send", "傳送失敗"), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(ctx.tr("找回账号 / 重置密码", "Account Recovery", "找回帳號／重設密碼"))
            .setMessage(
                ctx.tr(
                    "验证码邮件会同时附带该邮箱绑定的用户名。",
                    "The email also lists any usernames linked to this address.",
                    "驗證碼信件會同時附帶該信箱綁定的使用者名稱。"
                )
            )
            .setView(layout)
            .setPositiveButton(ctx.tr("重置密码", "Reset Password", "重設密碼"), null)
            .setNegativeButton(getString(R.string.common_cancel), null)
            .create()

        dialog.setOnShowListener {
            val btnOk = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnOk.setOnClickListener {
                val email = etEmail.text.toString().trim()
                val code = etCode.text.toString().trim()
                val pw1 = etNewPass.text.toString()
                val pw2 = etConfirmPass.text.toString()
                val optUser = etOptUser.text.toString().trim().ifEmpty { null }

                if (!email.contains("@") || code.length != 6) {
                    Toast.makeText(ctx, ctx.tr("请填写邮箱和 6 位验证码", "Enter email and 6-digit code", "請填寫信箱與 6 位驗證碼"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val pwErr = SponsorManager.validatePasswordStrength(ctx, pw1)
                if (pwErr != null) {
                    Toast.makeText(ctx, pwErr, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (pw1 != pw2) {
                    Toast.makeText(ctx, ctx.tr("两次输入的新密码不一致", "New passwords do not match", "兩次輸入的新密碼不一致"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                btnOk.isEnabled = false
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.resetPasswordByEmail(ctx.applicationContext, email, code, pw1, optUser)
                    withContext(Dispatchers.Main) {
                        btnOk.isEnabled = true
                        res.onSuccess { r ->
                            dialog.dismiss()
                            Toast.makeText(
                                ctx,
                                ctx.tr(
                                    "✅ 账号 @${r.username} 密码已重置，请登录",
                                    "✅ Password reset for @${r.username}. Please sign in.",
                                    "✅ 帳號 @${r.username} 密碼已重設，請登入"
                                ),
                                Toast.LENGTH_LONG
                            ).show()
                            showLoginDialog(prefillLast = false, prefillUsername = r.username)
                        }.onFailure { err ->
                            Toast.makeText(ctx, err.message ?: ctx.tr("重置失败", "Reset failed", "重設失敗"), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showAccountAppealDialog(appealEmail: String, username: String) {
        val ctx = requireContext()
        val emailDisplay = appealEmail.ifBlank {
            ctx.tr("作者公开联系邮箱（请在后台配置 APPEAL_EMAIL）", "Developer support email (not configured on server)", "開發者公開聯絡信箱（請在後台設定 APPEAL_EMAIL）")
        }
        val userLine = if (username.isNotBlank()) {
            ctx.tr("• 账号用户名：@$username\n", "• Username: @$username\n", "• 帳號使用者名稱：@$username\n")
        } else {
            ctx.tr("• 账号用户名（或绑定的旧邮箱）\n", "• Username (or previous email)\n", "• 帳號使用者名稱（或綁定的舊信箱）\n")
        }
        val msg = ctx.tr(
            "如果原绑定邮箱已彻底停用或无法收信，可通过人工申诉换绑邮箱：\n\n" +
                "1. 准备材料：\n$userLine" +
                "• 爱发电赞助/充值记录截图（含订单号与金额）\n" +
                "• 希望换绑的新邮箱地址\n\n" +
                "2. 发送邮件至：\n$emailDisplay\n\n" +
                "我们会定期查收申诉邮件，核对记录后为您安全换绑。",
            "If your current email is permanently inaccessible, request a manual email change:\n\n" +
                "1. Include:\n$userLine" +
                "• Afdian sponsorship receipt screenshot (order no. & amount)\n" +
                "• Your new email address\n\n" +
                "2. Send to:\n$emailDisplay\n\n" +
                "We will verify your records and update your email safely.",
            "如果原綁定信箱已停用或無法收信，可透過人工申訴換綁信箱：\n\n" +
                "1. 準備資料：\n$userLine" +
                "• 愛發電贊助紀錄截圖（含訂單號與金額）\n" +
                "• 希望換綁的新信箱地址\n\n" +
                "2. 寄信至：\n$emailDisplay\n\n" +
                "我們會定期查收申訴信件，核對紀錄後為您安全換綁。"
        )
        val builder = MaterialAlertDialogBuilder(ctx)
            .setTitle(ctx.tr("账号申诉换绑指引", "Account Appeal Guide", "帳號申訴換綁指引"))
            .setMessage(msg)
            .setPositiveButton(getString(R.string.common_ok), null)
        if (appealEmail.isNotBlank()) {
            builder.setNeutralButton(ctx.tr("复制申诉邮箱", "Copy Email", "複製申訴信箱")) { _, _ ->
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("appeal_email", appealEmail))
                Toast.makeText(ctx, ctx.tr("已复制：$appealEmail", "Copied: $appealEmail", "已複製：$appealEmail"), Toast.LENGTH_SHORT).show()
            }
        }
        builder.show()
    }

    private fun showEditEmailDialog() {
        val ctx = requireContext()
        val acct = SponsorManager.getCachedAccount(ctx) ?: return
        if (acct.totalAmountFen > 0L && acct.emailVerified) {
            showProtectedChangeEmailStep1(acct)
        } else {
            showBindAndVerifyEmailDialog(acct)
        }
    }

    private fun showBindAndVerifyEmailDialog(acct: UserAccountState) {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val etEmail = EditText(ctx).apply {
            hint = ctx.tr("输入找回邮箱，如 name@163.com", "Recovery email (e.g. name@example.com)", "輸入找回信箱，如 name@example.com")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(acct.email)
        }
        val codeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val etCode = EditText(ctx).apply {
            hint = ctx.tr("6 位邮箱验证码", "6-digit code", "6 位信箱驗證碼")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSend = Button(ctx).apply {
            text = ctx.tr("发验证码", "Send Code", "發驗證碼")
            textSize = 12f
        }
        codeRow.addView(etCode)
        codeRow.addView(btnSend)
        layout.addView(etEmail)
        layout.addView(codeRow)

        btnSend.setOnClickListener {
            val em = etEmail.text.toString().trim()
            if (!em.contains("@")) {
                Toast.makeText(ctx, ctx.tr("请输入有效的邮箱地址", "Enter a valid email address", "請輸入有效的信箱地址"), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnSend.isEnabled = false
            btnSend.text = ctx.tr("发送中…", "Sending…", "傳送中…")
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                val res = SponsorManager.sendEmailVerifyCode(ctx.applicationContext, purpose = "bind", email = em)
                withContext(Dispatchers.Main) {
                    btnSend.isEnabled = true
                    btnSend.text = ctx.tr("重新发送", "Resend", "重新傳送")
                    res.onSuccess { masked ->
                        val target = masked.ifBlank { em }
                        Toast.makeText(
                            ctx,
                            ctx.tr("验证码已发至 $target，10 分钟内有效", "Code sent to $target (valid 10 min)", "驗證碼已寄至 $target，10 分鐘內有效"),
                            Toast.LENGTH_LONG
                        ).show()
                    }.onFailure { err ->
                        Toast.makeText(ctx, err.message ?: ctx.tr("发送失败", "Failed to send", "傳送失敗"), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        val hintMsg = if (acct.totalAmountFen > 0L) {
            ctx.tr(
                "已赞助账号强烈建议完成邮箱验证，保障忘记密码或换机时的权益找回安全。",
                "Verify your email to protect your sponsored account and recover it anytime.",
                "已贊助帳號強烈建議完成信箱驗證，保障忘記密碼或換機時的權益找回安全。"
            )
        } else {
            ctx.tr(
                "验证邮箱后，忘记用户名或密码时可随时通过邮件自助找回。",
                "Verify your email so you can recover your account or reset your password anytime.",
                "驗證信箱後，忘記帳號或密碼時可隨時透過信件自助找回。"
            )
        }
        val builder = MaterialAlertDialogBuilder(ctx)
            .setTitle(ctx.tr("绑定并验证找回邮箱", "Bind & Verify Email", "綁定並驗證找回信箱"))
            .setMessage(hintMsg)
            .setView(layout)
            .setPositiveButton(ctx.tr("验证并绑定", "Verify & Bind", "驗證並綁定"), null)
            .setNegativeButton(getString(R.string.common_cancel), null)

        if (acct.totalAmountFen == 0L) {
            builder.setNeutralButton(ctx.tr("暂仅保存", "Save Only", "暫僅儲存")) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.updateEmail(ctx.applicationContext, etEmail.text.toString())
                    withContext(Dispatchers.Main) {
                        res.onSuccess {
                            if (_binding != null) refreshUi()
                            Toast.makeText(ctx, ctx.tr("邮箱已保存（未验证）", "Email saved (unverified)", "信箱已儲存（未驗證）"), Toast.LENGTH_SHORT).show()
                        }.onFailure { err ->
                            Toast.makeText(ctx, err.message ?: ctx.tr("保存失败", "Save failed", "儲存失敗"), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        val dialog = builder.create()
        dialog.setOnShowListener {
            val btnOk = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnOk.setOnClickListener {
                val em = etEmail.text.toString().trim()
                val code = etCode.text.toString().trim()
                if (!em.contains("@") || code.length != 6) {
                    Toast.makeText(ctx, ctx.tr("请填写邮箱与 6 位验证码", "Enter email and 6-digit code", "請填寫信箱與 6 位驗證碼"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                btnOk.isEnabled = false
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.confirmEmailBinding(ctx.applicationContext, em, code)
                    withContext(Dispatchers.Main) {
                        btnOk.isEnabled = true
                        res.onSuccess {
                            dialog.dismiss()
                            if (_binding != null) refreshUi()
                            Toast.makeText(
                                ctx,
                                ctx.tr("✅ 找回邮箱验证并绑定成功！", "✅ Recovery email verified!", "✅ 找回信箱驗證並綁定成功！"),
                                Toast.LENGTH_LONG
                            ).show()
                        }.onFailure { err ->
                            Toast.makeText(ctx, err.message ?: ctx.tr("验证失败", "Verification failed", "驗證失敗"), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showProtectedChangeEmailStep1(acct: UserAccountState) {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val codeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val etOldCode = EditText(ctx).apply {
            hint = ctx.tr("原邮箱 6 位验证码", "6-digit code from current email", "原信箱 6 位驗證碼")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSendOld = Button(ctx).apply {
            text = ctx.tr("发至原邮箱", "Send Code", "寄至原信箱")
            textSize = 12f
        }
        codeRow.addView(etOldCode)
        codeRow.addView(btnSendOld)
        layout.addView(codeRow)

        btnSendOld.setOnClickListener {
            btnSendOld.isEnabled = false
            btnSendOld.text = ctx.tr("发送中…", "Sending…", "傳送中…")
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                val res = SponsorManager.sendEmailVerifyCode(ctx.applicationContext, purpose = "change_old")
                withContext(Dispatchers.Main) {
                    btnSendOld.isEnabled = true
                    btnSendOld.text = ctx.tr("重新发送", "Resend", "重新傳送")
                    res.onSuccess { masked ->
                        val target = masked.ifBlank { acct.email }
                        Toast.makeText(
                            ctx,
                            ctx.tr("安全验证码已发送至原邮箱 $target", "Security code sent to $target", "安全驗證碼已寄至原信箱 $target"),
                            Toast.LENGTH_LONG
                        ).show()
                    }.onFailure { err ->
                        Toast.makeText(ctx, err.message ?: ctx.tr("发送失败", "Failed to send", "傳送失敗"), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(ctx.tr("更换邮箱 · 第 1 步（验证原邮箱）", "Change Email · Step 1 of 2", "更換信箱 · 第 1 步（驗證原信箱）"))
            .setMessage(
                ctx.tr(
                    "为保护已赞助账号安全，更换邮箱前需先验证当前绑定邮箱：${acct.email}",
                    "To protect your sponsored account, verify your current email first: ${acct.email}",
                    "為保護已贊助帳號安全，更換信箱前需先驗證目前綁定信箱：${acct.email}"
                )
            )
            .setView(layout)
            .setPositiveButton(ctx.tr("下一步", "Next", "下一步"), null)
            .setNeutralButton(ctx.tr("原邮箱不可用？申诉", "Lost Access?", "原信箱不可用？申訴")) { _, _ ->
                showAccountAppealDialog(acct.appealEmail, acct.username)
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .create()

        dialog.setOnShowListener {
            val btnNext = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnNext.setOnClickListener {
                val code = etOldCode.text.toString().trim()
                if (code.length != 6) {
                    Toast.makeText(ctx, ctx.tr("请输入 6 位验证码", "Enter the 6-digit code", "請輸入 6 位驗證碼"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                btnNext.isEnabled = false
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.verifyOldEmailCode(ctx.applicationContext, code)
                    withContext(Dispatchers.Main) {
                        btnNext.isEnabled = true
                        res.onSuccess { ticket ->
                            dialog.dismiss()
                            showProtectedChangeEmailStep2(ticket)
                        }.onFailure { err ->
                            Toast.makeText(ctx, err.message ?: ctx.tr("原邮箱校验失败", "Verification failed", "原信箱驗證失敗"), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showProtectedChangeEmailStep2(changeTicket: String) {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val etNewEmail = EditText(ctx).apply {
            hint = ctx.tr("输入新的找回邮箱", "New recovery email", "輸入新的找回信箱")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val codeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val etNewCode = EditText(ctx).apply {
            hint = ctx.tr("新邮箱 6 位验证码", "6-digit code", "新信箱 6 位驗證碼")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSendNew = Button(ctx).apply {
            text = ctx.tr("发至新邮箱", "Send Code", "寄至新信箱")
            textSize = 12f
        }
        codeRow.addView(etNewCode)
        codeRow.addView(btnSendNew)
        layout.addView(etNewEmail)
        layout.addView(codeRow)

        btnSendNew.setOnClickListener {
            val em = etNewEmail.text.toString().trim()
            if (!em.contains("@")) {
                Toast.makeText(ctx, ctx.tr("请输入有效的新邮箱地址", "Enter a valid new email", "請輸入有效的新信箱地址"), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnSendNew.isEnabled = false
            btnSendNew.text = ctx.tr("发送中…", "Sending…", "傳送中…")
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                val res = SponsorManager.sendEmailVerifyCode(
                    ctx.applicationContext,
                    purpose = "change_new",
                    email = em,
                    changeTicket = changeTicket
                )
                withContext(Dispatchers.Main) {
                    btnSendNew.isEnabled = true
                    btnSendNew.text = ctx.tr("重新发送", "Resend", "重新傳送")
                    res.onSuccess { masked ->
                        val target = masked.ifBlank { em }
                        Toast.makeText(
                            ctx,
                            ctx.tr("验证码已发至新邮箱 $target", "Code sent to $target", "驗證碼已寄至新信箱 $target"),
                            Toast.LENGTH_LONG
                        ).show()
                    }.onFailure { err ->
                        Toast.makeText(ctx, err.message ?: ctx.tr("发送失败", "Failed to send", "傳送失敗"), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(ctx.tr("更换邮箱 · 第 2 步（验证新邮箱）", "Change Email · Step 2 of 2", "更換信箱 · 第 2 步（驗證新信箱）"))
            .setMessage(
                ctx.tr(
                    "原邮箱校验已通过，请验证新邮箱完成换绑。",
                    "Current email verified. Now verify your new email.",
                    "原信箱驗證已通過，請驗證新信箱完成換綁。"
                )
            )
            .setView(layout)
            .setPositiveButton(ctx.tr("确认换绑", "Confirm", "確認換綁"), null)
            .setNegativeButton(getString(R.string.common_cancel), null)
            .create()

        dialog.setOnShowListener {
            val btnOk = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnOk.setOnClickListener {
                val em = etNewEmail.text.toString().trim()
                val code = etNewCode.text.toString().trim()
                if (!em.contains("@") || code.length != 6) {
                    Toast.makeText(ctx, ctx.tr("请填写新邮箱和 6 位验证码", "Enter new email and 6-digit code", "請填寫新信箱與 6 位驗證碼"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                btnOk.isEnabled = false
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.confirmEmailBinding(ctx.applicationContext, em, code, changeTicket)
                    withContext(Dispatchers.Main) {
                        btnOk.isEnabled = true
                        res.onSuccess {
                            dialog.dismiss()
                            if (_binding != null) refreshUi()
                            Toast.makeText(
                                ctx,
                                ctx.tr("✅ 邮箱已安全换绑并验证！", "✅ Recovery email updated!", "✅ 信箱已安全換綁並驗證！"),
                                Toast.LENGTH_LONG
                            ).show()
                        }.onFailure { err ->
                            Toast.makeText(ctx, err.message ?: ctx.tr("换绑失败", "Update failed", "換綁失敗"), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun onAvatarClicked() {
        val ctx = requireContext()
        if (!SponsorManager.isLoggedIn(ctx)) {
            Toast.makeText(
                ctx,
                ctx.tr("登录并赞助任意金额即可自定义专属头像", "Sign in and sponsor any amount to set a custom avatar", "登入並贊助任意金額即可自訂專屬頭像"),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val acct = SponsorManager.getCachedAccount(ctx) ?: return
        if (acct.totalAmountFen <= 0L) {
            MaterialAlertDialogBuilder(ctx)
                .setTitle(ctx.tr("自定义专属头像", "Custom Avatar", "自訂專屬頭像"))
                .setMessage(
                    ctx.tr(
                        "赞助任意金额（¥1 请吃颗糖起）即可解锁自定义头像，头像会同步展示在「我的」与赞助排行榜上。",
                        "Sponsor any amount (from ¥1) to unlock a custom avatar shown on your profile and the leaderboard.",
                        "贊助任意金額（¥1 請吃顆糖起）即可解鎖自訂頭像，將同步顯示在「我的」與贊助排行榜上。"
                    )
                )
                .setPositiveButton(ctx.tr("去赞助", "Support", "去贊助")) { _, _ ->
                    startActivity(Intent(ctx, SponsorActivity::class.java))
                }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
            return
        }
        val options = if (acct.avatarUrl.isNotBlank()) {
            arrayOf(
                ctx.tr("📷 从相册选择新头像", "📷 Choose New Photo", "📷 從相簿選擇新頭像"),
                ctx.tr("🔄 恢复默认勋章头像", "🔄 Reset to Default Badge", "🔄 恢復預設勳章頭像")
            )
        } else {
            arrayOf(ctx.tr("📷 从相册选择头像", "📷 Choose Photo", "📷 從相簿選擇頭像"))
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(ctx.tr("自定义头像", "Custom Avatar", "自訂頭像"))
            .setItems(options) { _, which ->
                if (which == 0) {
                    pickAvatarLauncher.launch("image/*")
                } else {
                    viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                        val res = SponsorManager.resetAvatar(ctx.applicationContext)
                        withContext(Dispatchers.Main) {
                            res.onSuccess {
                                lastLoadedAvatarUrl = ""
                                if (_binding != null) refreshUi()
                                Toast.makeText(
                                    ctx,
                                    ctx.tr("已恢复默认勋章头像", "Default badge avatar restored", "已恢復預設勳章頭像"),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }.onFailure { err ->
                                Toast.makeText(ctx, err.message ?: ctx.tr("重置失败", "Reset failed", "重設失敗"), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun showEditNicknameDialog() {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            hint = ctx.tr("输入你想在排行榜显示的昵称", "Enter leaderboard nickname", "輸入你想在排行榜顯示的暱稱")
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
                            Toast.makeText(
                                ctx,
                                ctx.tr("昵称已更新为：$saved", "Nickname updated: $saved", "暱稱已更新為：$saved"),
                                Toast.LENGTH_SHORT
                            ).show()
                        }.onFailure { err ->
                            Toast.makeText(ctx, err.message ?: ctx.tr("已保存至本地", "Saved locally", "已儲存至本機"), Toast.LENGTH_SHORT).show()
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
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                val msg = buildString {
                    append(
                        ctx.tr(
                            "账号累计赞助：${SponsorManager.formatYuan(status.totalAmountFen)}\n",
                            "Total Sponsored: ${SponsorManager.formatYuan(status.totalAmountFen)}\n",
                            "帳號累計贊助：${SponsorManager.formatYuan(status.totalAmountFen)}\n"
                        )
                    )
                    append(
                        ctx.tr(
                            "永久设备名额：${status.lifetimeSlotsTotal} 台（每累计 ¥10 +1 台）\n",
                            "Lifetime Slots: ${status.lifetimeSlotsTotal} (+1 per ¥10)\n",
                            "永久裝置名額：${status.lifetimeSlotsTotal} 台（每累計 ¥10 +1 台）\n"
                        )
                    )
                    append(
                        ctx.tr(
                            "荣誉称号：${localizedLevelTitle(status.celebrationLevel)}（Lv.${status.celebrationLevel}）\n\n",
                            "Rank: ${localizedLevelTitle(status.celebrationLevel)} (Lv.${status.celebrationLevel})\n\n",
                            "榮譽稱號：${localizedLevelTitle(status.celebrationLevel)}（Lv.${status.celebrationLevel}）\n\n"
                        )
                    )
                    if (records.isEmpty()) {
                        append(
                            ctx.tr(
                                "暂无赞助记录。\n本软件核心功能全部免费开源，每笔兑换的激活码/订单都会记录在此。",
                                "No records yet.\nAll features are free & open-source. Redeemed codes and orders appear here.",
                                "尚無贊助紀錄。\n本軟體核心功能完全免費開源，每筆兌換的啟動碼／訂單都會記錄在此。"
                            )
                        )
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

    private fun localizedLevelTitle(level: Int): String = when {
        level <= 0 -> getString(R.string.sponsor_level_0)
        level == 1 -> getString(R.string.sponsor_level_1)
        level == 2 -> getString(R.string.sponsor_level_2)
        level == 3 -> getString(R.string.sponsor_level_3)
        level == 4 -> getString(R.string.sponsor_level_4)
        else -> getString(R.string.sponsor_level_5)
    }
}
