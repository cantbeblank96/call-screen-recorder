package com.callrecorder.screen.sponsor

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.callrecorder.screen.R
import com.callrecorder.screen.databinding.ActivitySponsorBinding
import com.callrecorder.screen.i18n.tr
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated Sponsor Center:
 * - 4 cute pixel-art tiers (Candy ¥1, Bread ¥3, Coffee ¥10, Red Packet any amount)
 * - Cumulative accounting progress bar (e.g., 3×Bread + 1×Candy = ¥10 -> auto Lifetime)
 * - 6-tier Milestone Badge Wall (tap any unlocked badge to replay its exclusive celebration animation!)
 * - Personal Sponsorship History viewer (local + server synced)
 * - Live Supporter Leaderboard & total supporter counter + optional nickname editor
 */
class SponsorActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySponsorBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySponsorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.callrecorder.screen.ui.SystemBarInsets.apply(binding.root, binding.root)

        setupListeners()
        refreshStatusUi()
        loadLeaderboard()
        loadSponsorDanmaku()
    }

    override fun onResume() {
        super.onResume()
        refreshStatusUi()
        if (SponsorManager.isLoggedIn(this)) {
            lifecycleScope.launch(Dispatchers.IO) {
                val res = SponsorManager.fetchMeAndSync(applicationContext)
                if (res.isSuccess) {
                    withContext(Dispatchers.Main) {
                        refreshStatusUi()
                    }
                }
            }
        }
    }

    private fun setupListeners() {
        binding.btnSponsorBack.setOnClickListener { finish() }

        binding.cardTierCandy.setOnClickListener {
            openSponsorCheckout(tr("请吃颗糖 ¥1", "Candy ¥1", "請吃顆糖 ¥1"), "https://afdian.com/item/e6e97a0afdff11f1a740525400c8052f")
        }
        binding.cardTierBread.setOnClickListener {
            openSponsorCheckout(tr("请吃面包 ¥3", "Bread ¥3", "請吃麵包 ¥3"), "https://afdian.com/item/1a448b74fe0011f1947f52540083324c")
        }
        binding.cardTierCoffee.setOnClickListener {
            openSponsorCheckout(tr("请喝咖啡 ¥10", "Coffee ¥10", "請喝咖啡 ¥10"), "https://afdian.com/item/48e84eb6fe0011f193e3525400c8052f")
        }
        binding.cardTierRedPacket.setOnClickListener {
            openSponsorCheckout(tr("发个红包", "Red Packet", "發個紅包"), SponsorManager.getEffectiveAfdianUrl(this))
        }

        binding.btnActivateSponsorCode.setOnClickListener { showActivateCodeDialog() }
        binding.btnEditNickname.setOnClickListener { showEditNicknameDialog() }
        binding.btnSponsorHistory.setOnClickListener { showSponsorHistoryDialog() }
        binding.btnPreviewCelebration.setOnClickListener { showPreviewCelebrationPicker() }
        binding.btnToggleDanmaku.setOnClickListener {
            val paused = binding.sponsorDanmakuView.togglePaused()
            binding.btnToggleDanmaku.text = if (paused) tr("继续", "Resume", "繼續") else tr("暂停", "Pause", "暫停")
        }
        binding.sponsorDanmakuView.setOnClickListener {
            val paused = binding.sponsorDanmakuView.togglePaused()
            binding.btnToggleDanmaku.text = if (paused) tr("继续", "Resume", "繼續") else tr("暂停", "Pause", "暫停")
        }
    }

    private fun loadSponsorDanmaku() {
        lifecycleScope.launch(Dispatchers.IO) {
            val msgs = SponsorManager.fetchSponsorMessages(applicationContext, limit = 30)
            withContext(Dispatchers.Main) {
                if (msgs.isNotEmpty()) {
                    binding.cardDanmakuWall.visibility = View.VISIBLE
                    binding.sponsorDanmakuView.setMessages(msgs)
                } else {
                    binding.cardDanmakuWall.visibility = View.GONE
                }
            }
        }
    }

    private fun refreshStatusUi() {
        val status = SponsorManager.getSupporterStatus(this)
        val totalFen = status.totalAmountFen
        val nextFen = SponsorManager.nextMilestoneFen(totalFen)

        binding.tvCumulativeTotal.text = getString(R.string.sponsor_cumulative_total, SponsorManager.formatYuan(totalFen))

        if (totalFen >= SponsorManager.LIFETIME_THRESHOLD_FEN) {
            val lifetimeSlots = (totalFen / SponsorManager.LIFETIME_THRESHOLD_FEN).toInt()
            val curTitle = SponsorManager.levelTitle(this, status.celebrationLevel)
            binding.tvHonorSubtitle.text = tr(
                "🎉 $curTitle · 永久名额 $lifetimeSlots 台 · ${status.nickname}",
                "🎉 $curTitle · $lifetimeSlots lifetime slots · ${status.nickname}",
                "🎉 $curTitle · 永久名額 $lifetimeSlots 台 · ${status.nickname}"
            )
            val currentFloor = if (status.celebrationLevel <= 1) {
                SponsorManager.LIFETIME_THRESHOLD_FEN
            } else {
                nextFen / 2L
            }
            val span = (nextFen - currentFloor).coerceAtLeast(1L)
            val prog = ((totalFen - currentFloor) * 1000L / span).toInt().coerceIn(0, 1000)
            binding.progressCumulative.max = 1000
            binding.progressCumulative.progress = prog
            val remainFen = (nextFen - totalFen).coerceAtLeast(0L)
            val nextLevelTitle = SponsorManager.levelTitle(this, status.celebrationLevel + 1)
            binding.tvMilestoneHint.text = tr(
                "再累计 ${SponsorManager.formatYuan(remainFen)} 解锁「$nextLevelTitle」",
                "${SponsorManager.formatYuan(remainFen)} more to unlock \"$nextLevelTitle\"",
                "再累計 ${SponsorManager.formatYuan(remainFen)} 解鎖「$nextLevelTitle」"
            )
        } else {
            val remainFen = (SponsorManager.LIFETIME_THRESHOLD_FEN - totalFen).coerceAtLeast(0L)
            binding.tvHonorSubtitle.text = if (status.isSupporter) {
                tr(
                    "❤️ 感谢支持 · ${status.tierLabel} · ${status.nickname}",
                    "❤️ Thank you · ${status.tierLabel} · ${status.nickname}",
                    "❤️ 感謝支持 · ${status.tierLabel} · ${status.nickname}"
                )
            } else {
                tr(
                    "核心功能免费开源，累计满 ¥10 解锁永久免打扰",
                    "Free & open-source · Reach ¥10 for lifetime ad-free",
                    "核心功能免費開源，累計滿 ¥10 解鎖永久免打擾"
                )
            }
            binding.progressCumulative.max = SponsorManager.LIFETIME_THRESHOLD_FEN.toInt()
            binding.progressCumulative.progress = totalFen.toInt().coerceIn(0, SponsorManager.LIFETIME_THRESHOLD_FEN.toInt())
            binding.tvMilestoneHint.text = tr(
                "距离永久免打扰还差 ${SponsorManager.formatYuan(remainFen)}",
                "${SponsorManager.formatYuan(remainFen)} away from lifetime ad-free",
                "距離永久免打擾還差 ${SponsorManager.formatYuan(remainFen)}"
            )
        }

        renderBadgeWall(totalFen)
    }

    private fun localizedBadgeTitle(level: Int): String = when (level) {
        0 -> getString(R.string.badge_title_0)
        1 -> getString(R.string.badge_title_1)
        2 -> getString(R.string.badge_title_2)
        3 -> getString(R.string.badge_title_3)
        4 -> getString(R.string.badge_title_4)
        else -> getString(R.string.badge_title_5)
    }

    private fun renderBadgeWall(totalFen: Long) {
        val badges = SponsorManager.MILESTONE_BADGES
        val unlockedCount = badges.count { totalFen >= it.requiredFen }
        binding.tvBadgeCountSummary.text = getString(R.string.sponsor_badge_count, unlockedCount, badges.size)

        val container = binding.containerBadgeWall
        container.removeAllViews()

        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        // 2 rows × 3 columns grid
        badges.chunked(3).forEachIndexed { rowIdx, rowBadges ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIdx > 0) topMargin = dp(8)
                }
            }

            rowBadges.forEachIndexed { colIdx, badge ->
                val unlocked = totalFen >= badge.requiredFen
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(8), dp(10), dp(8), dp(10))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIdx > 0) marginStart = dp(8)
                    }
                    background = GradientDrawable().apply {
                        cornerRadius = dp(14).toFloat()
                        if (unlocked) {
                            setColor(Color.argb(30, 16, 185, 129))
                            setStroke(dp(1), Color.argb(140, 16, 185, 129))
                        } else {
                            setColor(Color.argb(14, 128, 128, 128))
                            setStroke(dp(1), Color.argb(40, 128, 128, 128))
                        }
                    }
                    alpha = if (unlocked) 1f else 0.52f
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        val badgeTitle = localizedBadgeTitle(badge.level)
                        if (unlocked) {
                            triggerCelebration(
                                level = badge.level,
                                totalFen = totalFen,
                                title = tr(
                                    "${badge.emoji} ${badgeTitle}勋章",
                                    "${badge.emoji} $badgeTitle Badge",
                                    "${badge.emoji} ${badgeTitle}勳章"
                                )
                            )
                        } else {
                            val remain = (badge.requiredFen - totalFen).coerceAtLeast(0L)
                            Toast.makeText(
                                this@SponsorActivity,
                                tr(
                                    "累计满 ${SponsorManager.formatYuan(badge.requiredFen)} 即可点亮「$badgeTitle」勋章（还差 ${SponsorManager.formatYuan(remain)}）；右上角“预览特效”可抢先体验~",
                                    "Reach ${SponsorManager.formatYuan(badge.requiredFen)} to unlock \"$badgeTitle\" (${SponsorManager.formatYuan(remain)} left). Tap Preview FX to try it!",
                                    "累計滿 ${SponsorManager.formatYuan(badge.requiredFen)} 即可點亮「$badgeTitle」勳章（還差 ${SponsorManager.formatYuan(remain)}）；右上角「特效預覽」可搶先體驗~"
                                ),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }

                val tvEmoji = TextView(this).apply {
                    text = if (unlocked) badge.emoji else "🔒"
                    textSize = 22f
                }
                val tvTitle = TextView(this).apply {
                    text = localizedBadgeTitle(badge.level)
                    textSize = 12f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setPadding(0, dp(4), 0, 0)
                    maxLines = 1
                }
                val tvSub = TextView(this).apply {
                    text = if (unlocked) {
                        getString(R.string.sponsor_badge_replay)
                    } else {
                        getString(R.string.sponsor_badge_locked, SponsorManager.formatYuan(badge.requiredFen))
                    }
                    textSize = 10.5f
                    if (unlocked) setTextColor(0xFF059669.toInt())
                    setPadding(0, dp(2), 0, 0)
                    maxLines = 1
                }

                tile.addView(tvEmoji)
                tile.addView(tvTitle)
                tile.addView(tvSub)
                row.addView(tile)
            }
            container.addView(row)
        }
    }

    private fun showSponsorHistoryDialog() {
        val status = SponsorManager.getSupporterStatus(this)
        lifecycleScope.launch(Dispatchers.IO) {
            val records = SponsorManager.fetchSponsorHistory(applicationContext)
            withContext(Dispatchers.Main) {
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                val levelTitle = SponsorManager.levelTitle(this@SponsorActivity, status.celebrationLevel)
                val unlocked = SponsorManager.MILESTONE_BADGES.count { status.totalAmountFen >= it.requiredFen }
                val msg = buildString {
                    append(
                        tr(
                            "当前累计赞助：${SponsorManager.formatYuan(status.totalAmountFen)}\n",
                            "Total Sponsored: ${SponsorManager.formatYuan(status.totalAmountFen)}\n",
                            "目前累計贊助：${SponsorManager.formatYuan(status.totalAmountFen)}\n"
                        )
                    )
                    append(
                        tr(
                            "荣誉称号：$levelTitle（Lv.${status.celebrationLevel}）\n",
                            "Rank: $levelTitle (Lv.${status.celebrationLevel})\n",
                            "榮譽稱號：$levelTitle（Lv.${status.celebrationLevel}）\n"
                        )
                    )
                    append(
                        tr(
                            "已点亮勋章：$unlocked / ${SponsorManager.MILESTONE_BADGES.size} 枚\n\n",
                            "Badges Unlocked: $unlocked / ${SponsorManager.MILESTONE_BADGES.size}\n\n",
                            "已點亮勳章：$unlocked / ${SponsorManager.MILESTONE_BADGES.size} 枚\n\n"
                        )
                    )
                    if (records.isEmpty()) {
                        append(
                            tr(
                                "暂无赞助记录。\n\n本软件所有功能完全免费且开源，赞助纯属自愿；每笔通过激活码录入的赞助都会按时间记录在这里，并自动累计升级。",
                                "No records yet.\n\nAll features are free and open-source. Every redeemed code or order is tracked here.",
                                "尚無贊助紀錄。\n\n本軟體所有功能完全免費且開源，贊助純屬自願；每筆透過啟動碼兌換的贊助都會按時間記錄在這裡，並自動累計升級。"
                            )
                        )
                    } else {
                        append(
                            tr(
                                "过往赞助明细（共 ${records.size} 笔）：\n",
                                "History (${records.size}):\n",
                                "過往贊助明細（共 ${records.size} 筆）：\n"
                            )
                        )
                        records.forEachIndexed { idx, rec ->
                            val dateStr = if (rec.timestampSec > 0L) {
                                fmt.format(Date(rec.timestampSec * 1000L))
                            } else {
                                tr("时间未知", "Unknown date", "時間未知")
                            }
                            val tierName = when (rec.tier.uppercase(Locale.US)) {
                                "CANDY", "QUARTERLY" -> tr("🍬 吃颗糖", "🍬 Candy", "🍬 吃顆糖")
                                "BREAD", "YEARLY" -> tr("🍞 吃个面包", "🍞 Bread", "🍞 吃個麵包")
                                "COFFEE", "LIFETIME" -> tr("☕ 喝杯咖啡", "☕ Coffee", "☕ 喝杯咖啡")
                                "REDPACKET" -> tr("🧧 发个红包", "🧧 Red Packet", "🧧 發個紅包")
                                else -> tr("❤️ 赞助", "❤️ Support", "❤️ 贊助")
                            }
                            append("\n${idx + 1}. $dateStr  $tierName  +${SponsorManager.formatYuan(rec.amountFen)}")
                            if (rec.cumulativeAfterFen > 0L) {
                                append(
                                    tr(
                                        "（累计 ${SponsorManager.formatYuan(rec.cumulativeAfterFen)}）",
                                        " (Total ${SponsorManager.formatYuan(rec.cumulativeAfterFen)})",
                                        "（累計 ${SponsorManager.formatYuan(rec.cumulativeAfterFen)}）"
                                    )
                                )
                            }
                            if (rec.maskedCode.isNotEmpty()) {
                                append(
                                    tr(
                                        "\n    激活码：${rec.maskedCode}",
                                        "\n    Code: ${rec.maskedCode}",
                                        "\n    啟動碼：${rec.maskedCode}"
                                    )
                                )
                            }
                        }
                    }
                }

                MaterialAlertDialogBuilder(this@SponsorActivity)
                    .setTitle(tr("📜 我的赞助记录", "📜 Sponsor History", "📜 我的贊助紀錄"))
                    .setMessage(msg)
                    .setPositiveButton(getString(R.string.common_ok), null)
                    .show()
            }
        }
    }

    private fun openSponsorCheckout(tierLabel: String, targetUrl: String) {
        Toast.makeText(
            this,
            tr(
                "前往爱发电：$tierLabel，付款后返回粘贴激活码或订单号即可解锁",
                "Opening Afdian ($tierLabel). Paste your code or order no. here after checkout.",
                "前往愛發電：$tierLabel，付款後返回貼上啟動碼或訂單號即可解鎖"
            ),
            Toast.LENGTH_LONG
        ).show()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
        } catch (_: Throwable) {
            Toast.makeText(this, tr("未找到可用的浏览器", "No browser app found", "找不到可用的瀏覽器"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showActivateCodeDialog() {
        if (!SponsorManager.isLoggedIn(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(tr("请先登录", "Sign In Required", "請先登入"))
                .setMessage(
                    tr(
                        "登录后可绑定累计金额与永久设备名额，新注册立送 30 天免打扰。",
                        "Sign in to link your total and lifetime device slots. New accounts get 30 days ad-free.",
                        "登入後可綁定累計金額與永久裝置名額，新註冊立送 30 天免打擾。"
                    )
                )
                .setPositiveButton(tr("去登录", "Sign In", "去登入")) { _, _ -> finish() }
                .setNegativeButton(getString(R.string.common_cancel), null)
                .show()
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val etCode = EditText(this).apply {
            hint = tr("CSR- 激活码或爱发电订单号", "CSR- code or Afdian order no.", "CSR- 啟動碼或愛發電訂單號")
        }
        val etNick = EditText(this).apply {
            hint = tr("排行榜昵称 · 选填", "Leaderboard nickname (optional)", "排行榜暱稱 · 選填")
            val curNick = SponsorManager.getLocalNickname(this@SponsorActivity)
            setText(curNick.takeIf { it != "热心朋友" && it != "熱心朋友" && it != "Kind Friend" } ?: "")
        }
        layout.addView(etCode)
        layout.addView(etNick)

        MaterialAlertDialogBuilder(this)
            .setTitle(tr("兑换激活码 / 订单号", "Redeem Code / Order No.", "兌換啟動碼 / 訂單號"))
            .setMessage(
                tr(
                    "粘贴爱发电私信中的 CSR- 激活码，或直接粘贴爱发电订单号。",
                    "Paste your CSR- code from Afdian messages or your Afdian order number.",
                    "貼上愛發電私訊中的 CSR- 啟動碼，或直接貼上愛發電訂單號。"
                )
            )
            .setView(layout)
            .setPositiveButton(tr("兑换", "Redeem", "兌換")) { _, _ ->
                val code = etCode.text.toString().trim()
                val nick = etNick.text.toString().trim().ifEmpty { null }
                if (code.isEmpty()) return@setPositiveButton

                lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.activateCode(applicationContext, code, nick)
                    withContext(Dispatchers.Main) {
                        res.onSuccess { status ->
                            refreshStatusUi()
                            loadLeaderboard()
                            val levelName = SponsorManager.levelTitle(this@SponsorActivity, status.celebrationLevel)
                            triggerCelebration(
                                level = status.celebrationLevel,
                                totalFen = status.totalAmountFen,
                                title = tr("🎉 感谢支持！$levelName", "🎉 Thank You! $levelName", "🎉 感謝支持！$levelName")
                            )
                        }.onFailure { err ->
                            Toast.makeText(
                                this@SponsorActivity,
                                err.message ?: tr("激活失败", "Redemption failed", "啟用失敗"),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun showEditNicknameDialog() {
        val input = EditText(this).apply {
            hint = tr("输入你想在排行榜显示的昵称", "Enter leaderboard nickname", "輸入你想在排行榜顯示的暱稱")
            setText(SponsorManager.getLocalNickname(this@SponsorActivity))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(tr("设置排行榜展示昵称", "Leaderboard Nickname", "設定排行榜顯示暱稱"))
            .setMessage(
                tr(
                    "赞助排行榜默认匿名显示为“热心朋友”，你也可以自定义昵称展示给其他用户：",
                    "Shown as \"Kind Friend\" by default. Set a custom display name:",
                    "贊助排行榜預設匿名顯示為「熱心朋友」，你也可以自訂暱稱顯示給其他使用者："
                )
            )
            .setView(input)
            .setPositiveButton(getString(R.string.common_save)) { _, _ ->
                val nick = input.text.toString().trim()
                if (nick.isEmpty()) return@setPositiveButton
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.updateNickname(applicationContext, nick)
                    withContext(Dispatchers.Main) {
                        res.onSuccess { saved ->
                            Toast.makeText(
                                this@SponsorActivity,
                                tr("昵称已更新为：$saved", "Nickname updated: $saved", "暱稱已更新為：$saved"),
                                Toast.LENGTH_SHORT
                            ).show()
                            refreshStatusUi()
                            loadLeaderboard()
                        }.onFailure { err ->
                            Toast.makeText(
                                this@SponsorActivity,
                                err.message ?: tr("更新失败", "Update failed", "更新失敗"),
                                Toast.LENGTH_LONG
                            ).show()
                            refreshStatusUi()
                        }
                    }
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun showPreviewCelebrationPicker() {
        val tiers = arrayOf(
            tr("Lv.0 🍬 甜蜜初遇 · 糖果派对", "Lv.0 🍬 Sweet Start · Candy Party", "Lv.0 🍬 甜蜜初遇 · 糖果派對"),
            tr("Lv.1 ☕ 永恒咖啡 · 金色旭日", "Lv.1 ☕ Eternal Coffee · Golden Sunburst", "Lv.1 ☕ 永恆咖啡 · 金色旭日"),
            tr("Lv.2 🎇 璀璨星光 · 极光烟花", "Lv.2 🎇 Starlight · Aurora Fireworks", "Lv.2 🎇 璀璨星光 · 極光煙火"),
            tr("Lv.3 ☄️ 炽焰流星 · 流星风暴", "Lv.3 ☄️ Blazing Meteor · Meteor Storm", "Lv.3 ☄️ 熾焰流星 · 流星風暴"),
            tr("Lv.4 👑 皇冠超新星 · 银河星环", "Lv.4 👑 Crown Nova · Galaxy Rings", "Lv.4 👑 皇冠超新星 · 銀河星環"),
            tr("Lv.5 🌌 宇宙传奇 · 曲速星门", "Lv.5 🌌 Cosmic Legend · Warp Gate", "Lv.5 🌌 宇宙傳奇 · 曲速星門")
        )
        val previewAmounts = longArrayOf(300L, 1000L, 2000L, 4000L, 8000L, 16000L)
        MaterialAlertDialogBuilder(this)
            .setTitle(tr("特效预览", "Preview FX", "特效預覽"))
            .setItems(tiers) { _, which ->
                triggerCelebration(
                    level = which,
                    totalFen = previewAmounts[which],
                    title = "✨ ${SponsorManager.levelTitle(this, which)}"
                )
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun triggerCelebration(level: Int, totalFen: Long, title: String) {
        val amount = SponsorManager.formatYuan(totalFen)
        val subtitle = when {
            level >= 5 -> tr(
                "累计赞助 $amount · 曲速星门已开启！\n您已成为开源殿堂的宇宙传奇大佬，致以最高敬意！",
                "Total $amount · Warp Gate Opened!\nCosmic Legend of Open Source — highest salute!",
                "累計贊助 $amount · 曲速星門已開啟！\n您已成為開源殿堂的宇宙傳奇大佬，致以最高敬意！"
            )
            level == 4 -> tr(
                "累计赞助 $amount · 皇冠银河超新星降临！\n万分感谢大佬对开源项目的鼎力支持！",
                "Total $amount · Crown Nova Arrived!\nHuge thanks for championing open source!",
                "累計贊助 $amount · 皇冠銀河超新星降臨！\n萬分感謝大佬對開源專案的鼎力支持！"
            )
            level == 3 -> tr(
                "累计赞助 $amount · 雷电炽焰流星风暴为你绽放！\n已永久免打扰，祝你每天好心情！",
                "Total $amount · Meteor Storm Unleashed!\nLifetime ad-free active — have a great day!",
                "累計贊助 $amount · 雷電熾焰流星風暴為你綻放！\n已永久免打擾，祝你每天好心情！"
            )
            level == 2 -> tr(
                "累计赞助 $amount · 极光与霓虹烟花已点亮夜空！\n感谢你让这个开源工具走得更远！",
                "Total $amount · Aurora & Fireworks Lit Up!\nThanks for helping this project go further!",
                "累計贊助 $amount · 極光與霓虹煙火已點亮夜空！\n感謝你讓這個開源工具走得更遠！"
            )
            level == 1 -> tr(
                "累计赞助 $amount · 永久免打扰已解锁！\n这杯黄金咖啡太香了，写代码更有动力啦！",
                "Total $amount · Lifetime Ad-Free Unlocked!\nThanks for the coffee — fueled to keep building!",
                "累計贊助 $amount · 永久免打擾已解鎖！\n這杯黃金咖啡太香了，寫程式更有動力啦！"
            )
            else -> tr(
                "累计赞助 $amount · 甜蜜糖果派对开启！\n累计满 ¥10 即可自动升级永久免打扰哦~",
                "Total $amount · Candy Party Started!\nReach ¥10 total to unlock lifetime ad-free!",
                "累計贊助 $amount · 甜蜜糖果派對開啟！\n累計滿 ¥10 即可自動升級永久免打擾喔~"
            )
        }
        binding.celebrationOverlay.play(
            celebrationLevel = level,
            title = title,
            subtitle = subtitle
        )
    }

    private fun loadLeaderboard() {
        val serverUrl = SponsorManager.getServerBaseUrl(this)
        if (serverUrl.isEmpty()) {
            binding.tvSupporterCountBadge.text = getString(R.string.sponsor_leaderboard_pending)
            binding.tvLeaderboardHint.visibility = View.VISIBLE
            binding.tvLeaderboardHint.text = getString(R.string.sponsor_leaderboard_no_server)
            binding.containerLeaderboardRows.removeAllViews()
            return
        }

        binding.tvLeaderboardHint.visibility = View.VISIBLE
        binding.tvLeaderboardHint.text = getString(R.string.sponsor_leaderboard_loading)
        lifecycleScope.launch(Dispatchers.IO) {
            val res = SponsorManager.fetchLeaderboard(applicationContext, limit = 20)
            withContext(Dispatchers.Main) {
                res.onSuccess { data ->
                    binding.tvSupporterCountBadge.text = getString(R.string.sponsor_leaderboard_badge_count, data.totalSupporters)
                    binding.containerLeaderboardRows.removeAllViews()
                    if (data.leaderboard.isEmpty()) {
                        binding.tvLeaderboardHint.visibility = View.VISIBLE
                        binding.tvLeaderboardHint.text = getString(R.string.sponsor_leaderboard_empty)
                    } else {
                        binding.tvLeaderboardHint.visibility = View.GONE
                        data.leaderboard.forEach { entry ->
                            binding.containerLeaderboardRows.addView(buildLeaderboardRow(entry))
                        }
                    }
                }.onFailure { err ->
                    binding.tvSupporterCountBadge.text = getString(R.string.sponsor_leaderboard_offline)
                    binding.tvLeaderboardHint.visibility = View.VISIBLE
                    binding.tvLeaderboardHint.text = err.message ?: getString(R.string.sponsor_leaderboard_offline)
                    binding.containerLeaderboardRows.removeAllViews()
                }
            }
        }
    }

    private fun buildLeaderboardRow(entry: LeaderboardEntry): View {
        val d = resources.displayMetrics.density
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
        }
        val medal = when (entry.rank) {
            1 -> "🥇"
            2 -> "🥈"
            3 -> "🥉"
            else -> "#${entry.rank}"
        }
        val tvRank = TextView(this).apply {
            text = medal
            textSize = if (entry.rank <= 3) 18f else 13f
            minWidth = (34 * d).toInt()
            gravity = Gravity.CENTER
        }
        val tvName = TextView(this).apply {
            text = "${entry.nickname}\n${SponsorManager.levelTitle(this@SponsorActivity, entry.level)}"
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * d).toInt()
            }
        }
        val tvAmount = TextView(this).apply {
            text = SponsorManager.formatYuan(entry.totalAmountFen)
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(0xFF059669.toInt())
        }
        row.addView(tvRank)
        if (entry.avatarUrl.isNotBlank()) {
            val sizePx = (34 * d).toInt()
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                    marginStart = (6 * d).toInt()
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                visibility = View.GONE
            }
            row.addView(iv)
            lifecycleScope.launch(Dispatchers.IO) {
                val bmp = AvatarHelper.loadCircularAvatar(applicationContext, entry.avatarUrl)
                withContext(Dispatchers.Main) {
                    if (!isDestroyed && bmp != null) {
                        iv.setImageBitmap(bmp)
                        iv.visibility = View.VISIBLE
                    }
                }
            }
        }
        row.addView(tvName)
        row.addView(tvAmount)
        return row
    }
}
