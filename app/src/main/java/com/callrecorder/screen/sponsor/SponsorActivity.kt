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
            openSponsorCheckout("请吃颗糖 ¥1", "https://afdian.com/item/e6e97a0afdff11f1a740525400c8052f")
        }
        binding.cardTierBread.setOnClickListener {
            openSponsorCheckout("请吃面包 ¥3", "https://afdian.com/item/1a448b74fe0011f1947f52540083324c")
        }
        binding.cardTierCoffee.setOnClickListener {
            openSponsorCheckout("请喝咖啡 ¥10", "https://afdian.com/item/48e84eb6fe0011f193e3525400c8052f")
        }
        binding.cardTierRedPacket.setOnClickListener {
            openSponsorCheckout("发个红包", SponsorManager.getEffectiveAfdianUrl(this))
        }

        binding.btnActivateSponsorCode.setOnClickListener { showActivateCodeDialog() }
        binding.btnEditNickname.setOnClickListener { showEditNicknameDialog() }
        binding.btnSponsorHistory.setOnClickListener { showSponsorHistoryDialog() }
        binding.btnPreviewCelebration.setOnClickListener { showPreviewCelebrationPicker() }
        binding.btnToggleDanmaku.setOnClickListener {
            val paused = binding.sponsorDanmakuView.togglePaused()
            binding.btnToggleDanmaku.text = if (paused) "继续" else "暂停"
        }
        binding.sponsorDanmakuView.setOnClickListener {
            val paused = binding.sponsorDanmakuView.togglePaused()
            binding.btnToggleDanmaku.text = if (paused) "继续" else "暂停"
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
            binding.tvHonorSubtitle.text =
                "🎉 ${status.levelTitle} · 永久名额 $lifetimeSlots 台 · ${status.nickname}"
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
            val nextLevelTitle = SponsorManager.levelTitle(status.celebrationLevel + 1)
            binding.tvMilestoneHint.text =
                "再累计 ${SponsorManager.formatYuan(remainFen)} 解锁「$nextLevelTitle」"
        } else {
            val remainFen = (SponsorManager.LIFETIME_THRESHOLD_FEN - totalFen).coerceAtLeast(0L)
            binding.tvHonorSubtitle.text = if (status.isSupporter) {
                "❤️ 感谢支持 · ${status.tierLabel} · ${status.nickname}"
            } else {
                "核心功能免费开源，累计满 ¥10 解锁永久免打扰"
            }
            binding.progressCumulative.max = SponsorManager.LIFETIME_THRESHOLD_FEN.toInt()
            binding.progressCumulative.progress = totalFen.toInt().coerceIn(0, SponsorManager.LIFETIME_THRESHOLD_FEN.toInt())
            binding.tvMilestoneHint.text =
                "距离永久免打扰还差 ${SponsorManager.formatYuan(remainFen)}"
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
                        if (unlocked) {
                            triggerCelebration(
                                level = badge.level,
                                totalFen = totalFen,
                                title = "${badge.emoji} ${badge.title}勋章"
                            )
                        } else {
                            val remain = (badge.requiredFen - totalFen).coerceAtLeast(0L)
                            Toast.makeText(
                                this@SponsorActivity,
                                "累计满 ${SponsorManager.formatYuan(badge.requiredFen)} 即可点亮「${badge.title}」勋章（还差 ${SponsorManager.formatYuan(remain)}）；右上角“预览特效”可抢先体验~",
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
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                val msg = buildString {
                    append("当前累计赞助：${SponsorManager.formatYuan(status.totalAmountFen)}\n")
                    append("荣誉称号：${status.levelTitle}（Lv.${status.celebrationLevel}）\n")
                    append("已点亮勋章：${SponsorManager.MILESTONE_BADGES.count { status.totalAmountFen >= it.requiredFen }} / ${SponsorManager.MILESTONE_BADGES.size} 枚\n\n")
                    if (records.isEmpty()) {
                        append("暂无赞助记录。\n\n本软件所有功能完全免费且开源，赞助纯属自愿；每笔通过激活码录入的赞助都会按时间记录在这里，并自动累计升级。")
                    } else {
                        append("过往赞助明细（共 ${records.size} 笔）：\n")
                        records.forEachIndexed { idx, rec ->
                            val dateStr = if (rec.timestampSec > 0L) fmt.format(Date(rec.timestampSec * 1000L)) else "时间未知"
                            val tierName = when (rec.tier.uppercase(Locale.US)) {
                                "CANDY", "QUARTERLY" -> "🍬 吃颗糖"
                                "BREAD", "YEARLY" -> "🍞 吃个面包"
                                "COFFEE", "LIFETIME" -> "☕ 喝杯咖啡"
                                "REDPACKET" -> "🧧 发个红包"
                                else -> "❤️ 赞助"
                            }
                            append("\n${idx + 1}. $dateStr  $tierName  +${SponsorManager.formatYuan(rec.amountFen)}")
                            if (rec.cumulativeAfterFen > 0L) {
                                append("（累计 ${SponsorManager.formatYuan(rec.cumulativeAfterFen)}）")
                            }
                            if (rec.maskedCode.isNotEmpty()) {
                                append("\n    激活码：${rec.maskedCode}")
                            }
                        }
                    }
                }

                MaterialAlertDialogBuilder(this@SponsorActivity)
                    .setTitle("📜 我的赞助记录")
                    .setMessage(msg)
                    .setPositiveButton("我知道了", null)
                    .show()
            }
        }
    }

    private fun openSponsorCheckout(tierLabel: String, targetUrl: String) {
        Toast.makeText(
            this,
            "前往爱发电：$tierLabel，付款后返回粘贴激活码或订单号即可解锁",
            Toast.LENGTH_LONG
        ).show()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
        } catch (_: Throwable) {
            Toast.makeText(this, "未找到可用的浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showActivateCodeDialog() {
        if (!SponsorManager.isLoggedIn(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle("请先登录")
                .setMessage("登录后可绑定累计金额与永久设备名额，新注册立送 30 天免打扰。")
                .setPositiveButton("去登录") { _, _ -> finish() }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val etCode = EditText(this).apply {
            hint = "CSR- 激活码或爱发电订单号"
        }
        val etNick = EditText(this).apply {
            hint = "排行榜昵称 · 选填"
            setText(SponsorManager.getLocalNickname(this@SponsorActivity).takeIf { it != "热心朋友" } ?: "")
        }
        layout.addView(etCode)
        layout.addView(etNick)

        MaterialAlertDialogBuilder(this)
            .setTitle("兑换激活码 / 订单号")
            .setMessage("粘贴爱发电私信中的 CSR- 激活码，或直接粘贴爱发电订单号。")
            .setView(layout)
            .setPositiveButton("兑换") { _, _ ->
                val code = etCode.text.toString().trim()
                val nick = etNick.text.toString().trim().ifEmpty { null }
                if (code.isEmpty()) return@setPositiveButton

                lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.activateCode(applicationContext, code, nick)
                    withContext(Dispatchers.Main) {
                        res.onSuccess { status ->
                            refreshStatusUi()
                            loadLeaderboard()
                            triggerCelebration(
                                level = status.celebrationLevel,
                                totalFen = status.totalAmountFen,
                                title = "🎉 感谢支持！${status.levelTitle}"
                            )
                        }.onFailure { err ->
                            Toast.makeText(this@SponsorActivity, err.message ?: "激活失败", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEditNicknameDialog() {
        val input = EditText(this).apply {
            hint = "输入你想在排行榜显示的昵称"
            setText(SponsorManager.getLocalNickname(this@SponsorActivity))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("设置排行榜展示昵称")
            .setMessage("赞助排行榜默认匿名显示为“热心朋友”，你也可以自定义昵称展示给其他用户：")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val nick = input.text.toString().trim()
                if (nick.isEmpty()) return@setPositiveButton
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = SponsorManager.updateNickname(applicationContext, nick)
                    withContext(Dispatchers.Main) {
                        res.onSuccess { saved ->
                            Toast.makeText(this@SponsorActivity, "昵称已更新为：$saved", Toast.LENGTH_SHORT).show()
                            refreshStatusUi()
                            loadLeaderboard()
                        }.onFailure { err ->
                            Toast.makeText(this@SponsorActivity, err.message ?: "更新失败", Toast.LENGTH_LONG).show()
                            refreshStatusUi()
                        }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showPreviewCelebrationPicker() {
        val tiers = arrayOf(
            "Lv.0 🍬 甜蜜初遇 · 糖果派对",
            "Lv.1 ☕ 永恒咖啡 · 金色旭日",
            "Lv.2 🎇 璀璨星光 · 极光烟花",
            "Lv.3 ☄️ 炽焰流星 · 流星风暴",
            "Lv.4 👑 皇冠超新星 · 银河星环",
            "Lv.5 🌌 宇宙传奇 · 曲速星门"
        )
        val previewAmounts = longArrayOf(300L, 1000L, 2000L, 4000L, 8000L, 16000L)
        MaterialAlertDialogBuilder(this)
            .setTitle("特效预览")
            .setItems(tiers) { _, which ->
                triggerCelebration(
                    level = which,
                    totalFen = previewAmounts[which],
                    title = "✨ ${SponsorManager.levelTitle(which)}"
                )
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun triggerCelebration(level: Int, totalFen: Long, title: String) {
        val subtitle = when {
            level >= 5 -> "累计赞助 ${SponsorManager.formatYuan(totalFen)} · 曲速星门已开启！\n您已成为开源殿堂的宇宙传奇大佬，致以最高敬意！"
            level == 4 -> "累计赞助 ${SponsorManager.formatYuan(totalFen)} · 皇冠银河超新星降临！\n万分感谢大佬对开源项目的鼎力支持！"
            level == 3 -> "累计赞助 ${SponsorManager.formatYuan(totalFen)} · 雷电炽焰流星风暴为你绽放！\n已永久免打扰，祝你每天好心情！"
            level == 2 -> "累计赞助 ${SponsorManager.formatYuan(totalFen)} · 极光与霓虹烟花已点亮夜空！\n感谢你让这个开源工具走得更远！"
            level == 1 -> "累计赞助 ${SponsorManager.formatYuan(totalFen)} · 永久免打扰已解锁！\n这杯黄金咖啡太香了，写代码更有动力啦！"
            else -> "累计赞助 ${SponsorManager.formatYuan(totalFen)} · 甜蜜糖果派对开启！\n累计满 ¥10 即可自动升级永久免打扰哦~"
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
            text = "${entry.nickname}\n${entry.levelTitle}"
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
