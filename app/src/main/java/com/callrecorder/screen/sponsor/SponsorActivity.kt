package com.callrecorder.screen.sponsor

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.callrecorder.screen.databinding.ActivitySponsorBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated Sponsor Center:
 * - 4 cute pixel-art tiers (Candy ¥1, Bread ¥3, Coffee ¥10, Red Packet any amount)
 * - Cumulative accounting progress bar (e.g., 3×Bread + 1×Candy = ¥10 -> auto Lifetime)
 * - Escalating pure-Canvas celebration animations every 2× above ¥10 (with instant previewer!)
 * - Live Supporter Leaderboard & total supporter counter + optional nickname editor
 */
class SponsorActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySponsorBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySponsorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupListeners()
        refreshStatusUi()
        loadLeaderboard()
    }

    private fun setupListeners() {
        binding.btnSponsorBack.setOnClickListener { finish() }

        binding.cardTierCandy.setOnClickListener {
            openSponsorCheckout("请作者吃颗糖（¥1 · 免 3 个月开屏）")
        }
        binding.cardTierBread.setOnClickListener {
            openSponsorCheckout("请作者吃个面包（¥3 · 免 1 年开屏）")
        }
        binding.cardTierCoffee.setOnClickListener {
            openSponsorCheckout("请作者喝杯咖啡（¥10 · 永久免打扰）")
        }
        binding.cardTierRedPacket.setOnClickListener {
            openSponsorCheckout("给作者发个红包（任意金额 · 累计满 ¥10 永久，倍增解锁华丽特效）")
        }

        binding.btnActivateSponsorCode.setOnClickListener { showActivateCodeDialog() }
        binding.btnEditNickname.setOnClickListener { showEditNicknameDialog() }
        binding.btnPreviewCelebration.setOnClickListener { showPreviewCelebrationPicker() }
    }

    private fun refreshStatusUi() {
        val status = SponsorManager.getSupporterStatus(this)
        val totalFen = status.totalAmountFen
        val nextFen = SponsorManager.nextMilestoneFen(totalFen)

        binding.tvCumulativeTotal.text = "已累计赞助 ${SponsorManager.formatYuan(totalFen)}"

        if (totalFen >= SponsorManager.LIFETIME_THRESHOLD_FEN) {
            binding.tvHonorSubtitle.text =
                "🎉 当前称号：${status.levelTitle}（Lv.${status.celebrationLevel}） · 已永久免打扰 · 昵称：${status.nickname}"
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
                "再累计 ${SponsorManager.formatYuan(remainFen)} 即可达到 ${SponsorManager.formatYuan(nextFen)}，解锁「$nextLevelTitle」更华丽粒子特效！"
        } else {
            val remainFen = (SponsorManager.LIFETIME_THRESHOLD_FEN - totalFen).coerceAtLeast(0L)
            binding.tvHonorSubtitle.text = if (status.isSupporter) {
                "❤️ 感谢支持！当前身份：${status.tierLabel} · 昵称：${status.nickname}"
            } else {
                "累计满 ¥10 自动升级永久免打扰；之后每翻一倍解锁更华丽庆祝动画！"
            }
            binding.progressCumulative.max = SponsorManager.LIFETIME_THRESHOLD_FEN.toInt()
            binding.progressCumulative.progress = totalFen.toInt().coerceIn(0, SponsorManager.LIFETIME_THRESHOLD_FEN.toInt())
            binding.tvMilestoneHint.text =
                "距离「永久免打扰（¥10）」还差 ${SponsorManager.formatYuan(remainFen)}（例：3 个面包 + 1 颗糖 = ¥10 自动永久）"
        }
    }

    private fun openSponsorCheckout(tierLabel: String) {
        Toast.makeText(
            this,
            "正在打开赞助页：$tierLabel\n赞助后获取激活码，返回此处输入即可累计金额并触发庆祝动画！",
            Toast.LENGTH_LONG
        ).show()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SponsorConfig.DEFAULT_AFDIAN_URL)))
        } catch (_: Throwable) {
            Toast.makeText(this, "未找到可用的浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showActivateCodeDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val etCode = EditText(this).apply {
            hint = "激活码（如 CSR-XXXX-XXXX-XXXX）"
        }
        val etNick = EditText(this).apply {
            hint = "上榜昵称（可选，默认“热心朋友”）"
            setText(SponsorManager.getLocalNickname(this@SponsorActivity).takeIf { it != "热心朋友" } ?: "")
        }
        layout.addView(etCode)
        layout.addView(etNick)

        MaterialAlertDialogBuilder(this)
            .setTitle("输入赞助激活码")
            .setMessage("同设备多笔赞助会自动累计金额；累计满 ¥10 立即永久免打扰并升级庆祝特效！")
            .setView(layout)
            .setPositiveButton("立即解锁") { _, _ ->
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
            "Lv.0 暖心支持（< ¥10 · 吃糖/面包）— 彩带爱心雨",
            "Lv.1 永久咖啡大佬（¥10）— 双侧金色礼炮 + 光环",
            "Lv.2 璀璨星光大佬（¥20 · 10×2）— 璀璨星光烟花",
            "Lv.3 炽焰传说大佬（¥40 · 10×4）— 霓虹流星雨 + 烟花",
            "Lv.4 皇冠荣耀大佬（¥80 · 10×8）— 银河超新星 + 3D星环"
        )
        val previewAmounts = longArrayOf(300L, 1000L, 2000L, 4000L, 8000L)
        MaterialAlertDialogBuilder(this)
            .setTitle("预览各档庆祝动画（纯 Canvas 零体积负担）")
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
            level >= 4 -> "累计赞助 ${SponsorManager.formatYuan(totalFen)} · 银河超新星荣耀降临！\n万分感谢大佬对开源项目的鼎力支持！"
            level == 3 -> "累计赞助 ${SponsorManager.formatYuan(totalFen)} · 霓虹流星雨为你绽放！\n已永久免打扰，祝你每天好心情！"
            level == 2 -> "累计赞助 ${SponsorManager.formatYuan(totalFen)} · 璀璨星光烟花已解锁！\n感谢你让这个开源工具走得更远！"
            level == 1 -> "累计赞助 ${SponsorManager.formatYuan(totalFen)} · 永久免打扰已解锁！\n这杯咖啡太香了，写代码更有动力啦！"
            else -> "累计赞助 ${SponsorManager.formatYuan(totalFen)} · 甜蜜能量已送达！\n累计满 ¥10 即可自动升级永久免打扰哦~"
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
            binding.tvSupporterCountBadge.text = "待连接后端"
            binding.tvLeaderboardHint.visibility = View.VISIBLE
            binding.tvLeaderboardHint.text =
                "暂未配置个人后端服务器地址（在「设置 → 服务器地址」填入你的服务端地址后，此处将实时展示总赞助人数与大佬排行榜）。"
            binding.containerLeaderboardRows.removeAllViews()
            return
        }

        binding.tvLeaderboardHint.visibility = View.VISIBLE
        binding.tvLeaderboardHint.text = "正在加载实时排行榜…"
        lifecycleScope.launch(Dispatchers.IO) {
            val res = SponsorManager.fetchLeaderboard(applicationContext, limit = 20)
            withContext(Dispatchers.Main) {
                res.onSuccess { data ->
                    binding.tvSupporterCountBadge.text = "已有 ${data.totalSupporters} 人赞助"
                    binding.containerLeaderboardRows.removeAllViews()
                    if (data.leaderboard.isEmpty()) {
                        binding.tvLeaderboardHint.visibility = View.VISIBLE
                        binding.tvLeaderboardHint.text = "还没有朋友上榜，快来成为第 1 位开源支持者吧！"
                    } else {
                        binding.tvLeaderboardHint.visibility = View.GONE
                        data.leaderboard.forEach { entry ->
                            binding.containerLeaderboardRows.addView(buildLeaderboardRow(entry))
                        }
                    }
                }.onFailure { err ->
                    binding.tvSupporterCountBadge.text = "离线模式"
                    binding.tvLeaderboardHint.visibility = View.VISIBLE
                    binding.tvLeaderboardHint.text = "暂未获取到榜单（${err.message ?: "网络不可用"}）"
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
        row.addView(tvName)
        row.addView(tvAmount)
        return row
    }
}
