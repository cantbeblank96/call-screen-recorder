package com.callrecorder.screen.sponsor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CountDownTimer
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.callrecorder.screen.R
import com.callrecorder.screen.i18n.tr
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Polite, transparent monthly sponsor splash dialog (shown at most 4 times per month).
 * - Tapping anywhere on the sponsor banner card opens the browser to the sponsor page.
 * - Shows monthly progress counter, total supporter count, and Top-3 sponsor leaderboard.
 * - Zero third-party ad SDKs, zero tracking.
 */
object SponsorSplashDialog {

    fun show(
        context: Context,
        card: RemoteSponsorCard,
        currentViewNumber: Int,
        isPreview: Boolean = false
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_sponsor_splash, null)
        val tvProgress = view.findViewById<TextView>(R.id.tvSplashProgress)
        val cardClickable = view.findViewById<View>(R.id.cardSplashClickable)
        val tvTitle = view.findViewById<TextView>(R.id.tvSplashTitle)
        val tvBody = view.findViewById<TextView>(R.id.tvSplashBody)
        val tvTapHint = view.findViewById<TextView>(R.id.tvSplashTapHint)
        val cardLeaderboard = view.findViewById<View>(R.id.cardSplashLeaderboard)
        val tvSupporterCount = view.findViewById<TextView>(R.id.tvSplashSupporterCount)
        val containerTop = view.findViewById<LinearLayout>(R.id.containerSplashTopSponsors)
        val btnOpenSponsorPage = view.findViewById<MaterialButton>(R.id.btnSplashOpenSponsorPage)
        val btnContinue = view.findViewById<MaterialButton>(R.id.btnSplashContinue)

        tvProgress.text = if (isPreview) {
            context.tr(
                "预览 · 每月最多展示 ${card.monthlyCap} 次",
                "Preview · Max ${card.monthlyCap}/month",
                "預覽 · 每月最多顯示 ${card.monthlyCap} 次"
            )
        } else {
            context.tr(
                "本月提示 $currentViewNumber / ${card.monthlyCap} · 满 ${card.monthlyCap} 次本月不再打扰",
                "Prompt $currentViewNumber / ${card.monthlyCap} this month · Max ${card.monthlyCap}/month",
                "本月提示 $currentViewNumber / ${card.monthlyCap} · 滿 ${card.monthlyCap} 次本月不再打擾"
            )
        }
        tvTitle.text = card.title
        tvBody.text = card.body
        tvTapHint.text = "👉 ${card.actionText}"

        // Populate Top-3 Leaderboard & supporter counter if available
        if (card.totalSupporters > 0 || card.topSponsors.isNotEmpty()) {
            cardLeaderboard.visibility = View.VISIBLE
            tvSupporterCount.text = context.tr(
                "🏆 赞助榜 · ${card.totalSupporters} 人支持",
                "🏆 Leaderboard · ${card.totalSupporters} supporters",
                "🏆 贊助榜 · ${card.totalSupporters} 人支持"
            )
            containerTop.removeAllViews()
            card.topSponsors.take(3).forEach { entry ->
                val medal = when (entry.rank) {
                    1 -> "🥇"
                    2 -> "🥈"
                    3 -> "🥉"
                    else -> "#${entry.rank}"
                }
                val levelLabel = SponsorManager.levelTitle(context, entry.level)
                val row = TextView(context).apply {
                    text = "$medal  ${entry.nickname} · $levelLabel  ${SponsorManager.formatYuan(entry.totalAmountFen)}"
                    textSize = 12.5f
                    setPadding(0, 4, 0, 4)
                }
                containerTop.addView(row)
            }
        } else {
            cardLeaderboard.visibility = View.GONE
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setView(view)
            .setCancelable(isPreview)
            .create()

        // Clicking the sponsor banner card jumps straight to the browser sponsor URL!
        cardClickable.setOnClickListener {
            openUrl(context, card.actionUrl.ifBlank { card.afdianUrl })
        }

        // Secondary button opens the full in-app SponsorActivity (4 pixel-art tiers + full leaderboard)
        btnOpenSponsorPage.setOnClickListener {
            dialog.dismiss()
            try {
                context.startActivity(Intent(context, SponsorActivity::class.java))
            } catch (_: Throwable) {
                openUrl(context, card.actionUrl.ifBlank { card.afdianUrl })
            }
        }

        var timer: CountDownTimer? = null
        if (isPreview) {
            btnContinue.text = context.getString(R.string.sponsor_splash_close_preview)
            btnContinue.isEnabled = true
            btnContinue.setOnClickListener { dialog.dismiss() }
        } else {
            btnContinue.isEnabled = false
            btnContinue.text = context.getString(R.string.sponsor_splash_continue_sec, card.countdownSec)
            timer = object : CountDownTimer(card.countdownSec * 1000L, 1000L) {
                override fun onTick(millisUntilFinished: Long) {
                    val sec = ((millisUntilFinished + 999L) / 1000L).coerceAtLeast(1L).toInt()
                    btnContinue.text = context.getString(R.string.sponsor_splash_continue_sec, sec)
                }

                override fun onFinish() {
                    btnContinue.isEnabled = true
                    btnContinue.text = context.getString(R.string.sponsor_splash_continue)
                    dialog.setCancelable(true)
                    btnContinue.setOnClickListener { dialog.dismiss() }
                }
            }.start()
        }

        dialog.setOnDismissListener {
            timer?.cancel()
            timer = null
        }
        dialog.show()
    }

    private fun openUrl(context: Context, url: String) {
        if (url.isBlank()) return
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(
                context,
                context.tr("未找到可用的浏览器", "No browser app found", "找不到可用的瀏覽器"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
