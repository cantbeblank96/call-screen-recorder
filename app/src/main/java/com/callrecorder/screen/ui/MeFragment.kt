package com.callrecorder.screen.ui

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
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.callrecorder.screen.BuildConfig
import com.callrecorder.screen.R
import com.callrecorder.screen.databinding.FragmentMeBinding
import com.callrecorder.screen.guide.DeviceGuideActivity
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

        if (loggedIn && acct != null) {
            binding.layoutMeLoggedOutBtns.visibility = View.GONE
            binding.layoutMeLoggedInBtns.visibility = View.VISIBLE
            binding.cardMeDevices.visibility = View.VISIBLE

            binding.tvMeNickname.text = "${acct.nickname} (@${acct.username})"
            binding.tvMeHonorTag.text = "${localizedLevelTitle(acct.celebrationLevel)} · 累计 ${SponsorManager.formatYuan(acct.totalAmountFen)} · 永久名额 ${acct.lifetimeSlotsTotal} 台 · 勋章 $unlockedBadges/${SponsorManager.MILESTONE_BADGES.size}"
            binding.tvMeAccountMeta.text = if (acct.email.isNotBlank()) {
                "UID #${acct.userId} · 找回邮箱：${acct.email}"
            } else {
                "UID #${acct.userId} · 未绑定找回邮箱（可点下方选填）"
            }

            renderDeviceCard(acct)
        } else {
            binding.layoutMeLoggedOutBtns.visibility = View.VISIBLE
            binding.layoutMeLoggedInBtns.visibility = View.GONE
            binding.cardMeDevices.visibility = View.GONE

            binding.tvMeNickname.text = "未登录（注册即送 30 天免打扰）"
            binding.tvMeHonorTag.text = "免手机号 · 免短信 · 跨手机同步累计金额与永久名额"
            binding.tvMeAccountMeta.text = "不登录也可 100% 免费使用全部录屏与录像库功能"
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
                    customUrl.isNotEmpty() -> "手动调试后端：$customUrl"
                    serverUrl.isNotEmpty() -> "自动寻址后端：$serverUrl"
                    else -> getString(R.string.me_server_not_configured)
                }
            } else {
                "云端服务已就绪（自动容灾连接）"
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
        binding.tvMeAboutCollapsedSummary.text = "v$verName · 100% 免费开源 · 查看设备信息与专属向导"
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
            "限时免打扰：有效至 ${fmt.format(Date(acct.tempExpiresAtSec * 1000L))}（剩 $remainDays 天，${if (acct.timedSlotAvailable) "空闲可迁入" else "已在某台手机生效"}）"
        } else {
            "限时免打扰：无"
        }
        val curSlotLabel = when (acct.currentDeviceSlot) {
            "LIFETIME" -> "✅ 本机已激活【永久免打扰】"
            "TIMED" -> "⏳ 本机已激活【限时免打扰】"
            else -> "⚪ 本机暂未分配免打扰名额"
        }

        binding.tvMeSlotSummary.text = buildString {
            append("$curSlotLabel\n")
            append("永久名额：已用 ${acct.lifetimeSlotsUsed} / 总计 ${acct.lifetimeSlotsTotal} 台（空闲 ${acct.lifetimeSlotsAvailable} 台）\n")
            append(timedDesc)
        }

        val canRelease = acct.currentDeviceSlot == "LIFETIME" || acct.currentDeviceSlot == "TIMED"
        val canClaim = (acct.currentDeviceSlot == "NONE" && (acct.lifetimeSlotsAvailable > 0 || acct.timedSlotAvailable)) ||
            (acct.currentDeviceSlot == "TIMED" && acct.lifetimeSlotsAvailable > 0)

        binding.btnMeReleaseSlot.visibility = if (canRelease) View.VISIBLE else View.GONE
        binding.btnMeClaimSlot.visibility = if (canClaim) View.VISIBLE else View.GONE
        if (canClaim) {
            binding.btnMeClaimSlot.text = if (acct.lifetimeSlotsAvailable > 0) {
                "✨ 迁入永久名额到本机"
            } else {
                "✨ 迁入限时权益到本机"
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
            "LIFETIME" -> "永久生效"
            "TIMED" -> "限时生效"
            else -> "未分配"
        }
        val title = TextView(ctx).apply {
            text = "${if (dev.isCurrent) "📱[本机] " else "📱 "}${dev.deviceName}\nID ${dev.maskedDeviceId} · $slotBadge"
            textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(title)

        if (!dev.isCurrent && dev.slotType != "NONE") {
            val btnForce = TextView(ctx).apply {
                text = "旧机丢失?"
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
                .setTitle("退出当前账号？")
                .setMessage("退出后本机将清除登录态（如需把权益迁给新手机，请先点「迁出本机权益」再退出）。")
                .setPositiveButton("退出登录") { _, _ ->
                    SponsorManager.logout(requireContext())
                    refreshUi()
                }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
        }

        binding.btnMeEditNickname.setOnClickListener { showEditNicknameDialog() }
        binding.btnMeEditEmail.setOnClickListener { showEditEmailDialog() }

        binding.btnMeSyncDevices.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                val res = SponsorManager.fetchMeAndSync(requireContext().applicationContext)
                withContext(Dispatchers.Main) {
                    res.onSuccess {
                        refreshUi()
                        Toast.makeText(requireContext(), "已同步最新设备与名额状态", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(requireContext(), err.message ?: "同步失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        binding.btnMeReleaseSlot.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("确认迁出本机免打扰权益？")
                .setMessage("点击确认后，本机将立刻联网释放当前免打扰名额并清除本机凭证；随后你可以在另一台手机登录同一账号并一键「迁入到本机」（剩余有效期完整保留）。")
                .setPositiveButton("确认迁出") { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                        val res = SponsorManager.releaseCurrentDeviceSlot(requireContext().applicationContext)
                        withContext(Dispatchers.Main) {
                            res.onSuccess {
                                refreshUi()
                                Toast.makeText(requireContext(), "✅ 本机权益已联网释出，请到目标手机点击「迁入免打扰到本机」", Toast.LENGTH_LONG).show()
                            }.onFailure { err ->
                                Toast.makeText(requireContext(), err.message ?: "迁出失败", Toast.LENGTH_LONG).show()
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
                        val label = if (state.currentDeviceSlot == "LIFETIME") "永久免打扰" else "限时免打扰"
                        Toast.makeText(requireContext(), "🎉 已成功将「$label」迁入到本机！", Toast.LENGTH_LONG).show()
                    }.onFailure { err ->
                        Toast.makeText(requireContext(), err.message ?: "迁入失败", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        binding.btnMeOpenSponsorCenter.setOnClickListener {
            startActivity(Intent(requireContext(), SponsorActivity::class.java))
        }

        binding.btnMeHistory.setOnClickListener { showSponsorHistoryDialog() }

        binding.btnMePreviewSplash.setOnClickListener {
            SponsorSplashDialog.show(requireContext(), SponsorManager.defaultPreviewCard(), 1, isPreview = true)
        }

        binding.btnMeFeedback.setOnClickListener {
            startActivity(FeedbackActivity.createIntent(requireContext()))
        }

        binding.btnMeServerUrl.setOnClickListener {
            val ctx = requireContext()
            val customNow = SponsorManager.getCustomServerBaseUrl(ctx)
            val activeNow = SponsorManager.getServerBaseUrl(ctx)
            val input = EditText(ctx).apply {
                hint = "留空即自动连接官方节点（也可填本地调试地址）"
                setText(customNow)
            }
            MaterialAlertDialogBuilder(ctx)
                .setTitle(getString(R.string.me_dialog_server_title))
                .setMessage(
                    "当前生效节点：${activeNow.ifEmpty { "自动探测中" }}\n\n" +
                        "留空保存将按优先级自动连接官方后端（直连节点 → 正式 HTTPS 域名 → GitHub 加密验签配置兜底）；" +
                        "仅本地联调或自建后端时才需手动填写地址。"
                )
                .setView(input)
                .setPositiveButton(getString(R.string.common_save)) { _, _ ->
                    SponsorManager.setCustomServerBaseUrl(ctx, input.text.toString())
                    refreshUi()
                    syncAccountSilently()
                }
                .setNeutralButton("恢复自动发现") { _, _ ->
                    SponsorManager.setCustomServerBaseUrl(ctx, "")
                    refreshUi()
                    viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                        val resolved = com.callrecorder.screen.sponsor.EndpointResolver.resolveActiveEndpoint(ctx.applicationContext, forceRefresh = true)
                        withContext(Dispatchers.Main) {
                            refreshUi()
                            Toast.makeText(ctx, "已恢复自动寻址：$resolved", Toast.LENGTH_SHORT).show()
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
            .setTitle("紧急强制迁出（旧机丢失/损坏专用）")
            .setMessage("正常换机建议在旧手机联网点「迁出本机权益」（无次数限制）。\n\n如果「${dev.deviceName}」已丢失或无法开机，可使用紧急强制迁出释放其名额（为防断网双开，该功能每 30 天仅限使用 1 次）。确认强制迁出吗？")
            .setPositiveButton("强制迁出") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.forceReleaseDeviceSlot(requireContext().applicationContext, dev.deviceHash)
                    withContext(Dispatchers.Main) {
                        res.onSuccess {
                            refreshUi()
                            Toast.makeText(requireContext(), "✅ 已强制释放旧机名额，现在可点「迁入免打扰到本机」", Toast.LENGTH_LONG).show()
                        }.onFailure { err ->
                            Toast.makeText(requireContext(), err.message ?: "操作失败", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun showRegisterDialog() {
        val ctx = requireContext()
        val pad = (20 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val etUser = EditText(ctx).apply {
            hint = "用户名（3~24 位，如 kevin96）"
            isSingleLine = true
        }
        val etPass = EditText(ctx).apply {
            hint = "密码（至少 6 位）"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val etEmail = EditText(ctx).apply {
            hint = "找回账号密码的邮箱（选填）"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val cbRemember = CheckBox(ctx).apply {
            text = "记住账号和密码（加密存储，支持一键切换）"
            textSize = 12.5f
            isChecked = SponsorManager.getRememberPasswordDefault(ctx)
        }
        layout.addView(etUser)
        layout.addView(etPass)
        layout.addView(etEmail)
        layout.addView(cbRemember)

        MaterialAlertDialogBuilder(ctx)
            .setTitle("🎁 注册账号（即送 30 天免打扰）")
            .setMessage("无需手机号与短信验证码！注册后本机立即获赠 30 天免打扰，且支持跨手机迁移赞助权益。")
            .setView(layout)
            .setPositiveButton("立即注册") { _, _ ->
                val u = etUser.text.toString().trim()
                val p = etPass.text.toString()
                val em = etEmail.text.toString().trim().ifEmpty { null }
                val remember = cbRemember.isChecked
                SponsorManager.setRememberPasswordDefault(ctx, remember)
                if (u.length < 3 || p.length < 6) {
                    Toast.makeText(ctx, "用户名至少 3 位、密码至少 6 位", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.register(ctx.applicationContext, u, p, em)
                    withContext(Dispatchers.Main) {
                        res.onSuccess { state ->
                            if (remember) {
                                SponsorManager.saveAccountCredential(ctx.applicationContext, state.username, p, state.nickname)
                            }
                            refreshUi()
                            val msg = if (state.bonusGranted) {
                                "🎉 注册成功！已赠送 ${state.bonusDays} 天免打扰到本机！"
                            } else {
                                "✅ 注册并登录成功！"
                            }
                            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                        }.onFailure { err ->
                            Toast.makeText(ctx, err.message ?: "注册失败", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun showLoginDialog(prefillLast: Boolean = true) {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }

        val saved = SponsorManager.getSavedAccounts(ctx)
        val etUser = EditText(ctx).apply {
            hint = "用户名"
            isSingleLine = true
        }
        val etPass = EditText(ctx).apply {
            hint = "密码"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val cbRemember = CheckBox(ctx).apply {
            text = "记住账号和密码（加密存储，支持一键切换）"
            textSize = 12.5f
            isChecked = SponsorManager.getRememberPasswordDefault(ctx)
        }

        if (saved.isNotEmpty()) {
            val lbl = TextView(ctx).apply {
                text = "已保存账号（点选自动填充）："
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

            if (prefillLast) {
                etUser.setText(saved.first().username)
                etPass.setText(saved.first().password)
            }
        }

        layout.addView(etUser)
        layout.addView(etPass)
        layout.addView(cbRemember)

        MaterialAlertDialogBuilder(ctx)
            .setTitle("登录账号")
            .setView(layout)
            .setPositiveButton("登录") { _, _ ->
                val u = etUser.text.toString().trim()
                val p = etPass.text.toString()
                val remember = cbRemember.isChecked
                SponsorManager.setRememberPasswordDefault(ctx, remember)
                if (u.isEmpty() || p.isEmpty()) return@setPositiveButton
                performLogin(u, p, remember)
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
                        "✅ 已切换至账号 ${state.nickname} (@${state.username})"
                    } else {
                        "✅ 登录成功，已同步账号与设备列表"
                    }
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(ctx, err.message ?: "登录失败", Toast.LENGTH_LONG).show()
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
                "✅ $display（当前登录）"
            } else {
                "👤 $display"
            }
        }.toTypedArray()

        MaterialAlertDialogBuilder(ctx)
            .setTitle("⚡ 快速切换账号")
            .setItems(labels) { _, which ->
                val picked: SavedAccount = saved[which]
                if (currentUser != null && picked.username.equals(currentUser, ignoreCase = true)) {
                    Toast.makeText(ctx, "当前已是该账号", Toast.LENGTH_SHORT).show()
                    return@setItems
                }
                Toast.makeText(ctx, "正在切换至 @${picked.username}...", Toast.LENGTH_SHORT).show()
                performLogin(picked.username, picked.password, remember = true, switchToast = true)
            }
            .setPositiveButton("➕ 登录其他账号") { _, _ -> showLoginDialog(prefillLast = false) }
            .setNeutralButton("🗑️ 管理已保存") { _, _ -> showManageSavedAccountsDialog() }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun showManageSavedAccountsDialog() {
        val ctx = requireContext()
        val saved = SponsorManager.getSavedAccounts(ctx)
        if (saved.isEmpty()) {
            Toast.makeText(ctx, "暂无已保存的账号密码", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = saved.map { "🗑️ 移除 @${it.username}${if (it.nickname.isNotBlank()) "（${it.nickname}）" else ""}" }.toTypedArray()
        MaterialAlertDialogBuilder(ctx)
            .setTitle("管理已保存账号（点选移除本地密码）")
            .setItems(labels) { _, which ->
                val target = saved[which]
                SponsorManager.removeSavedAccount(ctx, target.username)
                refreshUi()
                Toast.makeText(ctx, "已移除 @${target.username} 的本地记住密码", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showEditEmailDialog() {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            hint = "例如 name@example.com（留空可清除）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(SponsorManager.getCachedAccount(ctx)?.email ?: "")
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("设置找回账号密码邮箱（选填）")
            .setView(input)
            .setPositiveButton(getString(R.string.common_save)) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.updateEmail(ctx.applicationContext, input.text.toString())
                    withContext(Dispatchers.Main) {
                        res.onSuccess {
                            refreshUi()
                            Toast.makeText(ctx, "找回邮箱已更新", Toast.LENGTH_SHORT).show()
                        }.onFailure { err ->
                            Toast.makeText(ctx, err.message ?: "更新失败", Toast.LENGTH_SHORT).show()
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
                    append("账号累计赞助：${SponsorManager.formatYuan(status.totalAmountFen)}\n")
                    append("永久设备名额：${status.lifetimeSlotsTotal} 台（每累计 ¥10 +1 台）\n")
                    append("荣誉称号：${localizedLevelTitle(status.celebrationLevel)}（Lv.${status.celebrationLevel}）\n\n")
                    if (records.isEmpty()) {
                        append("暂无赞助记录。\n本软件核心功能全部免费开源，每笔兑换的激活码/订单都会记录在此。")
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
