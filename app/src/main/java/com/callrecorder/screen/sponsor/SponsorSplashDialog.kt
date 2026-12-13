package com.callrecorder.screen.sponsor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CountDownTimer
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Polite, transparent monthly sponsor splash dialog (shown at most 4 times per month).
 * Zero third-party ad SDKs, zero tracking, clear monthly progress counter.
 */
object SponsorSplashDialog {

    fun show(
        context: Context,
        card: RemoteSponsorCard,
        currentViewNumber: Int,
        isPreview: Boolean = false
    ) {
        val progressLine = if (isPreview) {
            "【预览效果】每月最多展示 ${card.monthlyCap} 次，看满即止；打赏 ¥1 起可免去展示"
        } else {
            "本月已支持作者 $currentViewNumber / ${card.monthlyCap} 次（满 ${card.monthlyCap} 次本月不再打扰）"
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(card.title)
            .setMessage("$progressLine\n\n${card.body}")
            .setCancelable(isPreview)
            .setPositiveButton(if (isPreview) "关闭预览" else "继续使用 (${card.countdownSec}s)", null)
            .setNeutralButton(card.actionText) { _, _ ->
                openUrl(context, card.actionUrl)
            }
            .create()

        var timer: CountDownTimer? = null
        dialog.setOnShowListener {
            val posBtn = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            if (isPreview) {
                posBtn.setOnClickListener { dialog.dismiss() }
            } else {
                posBtn.isEnabled = false
                timer = object : CountDownTimer(card.countdownSec * 1000L, 1000L) {
                    override fun onTick(millisUntilFinished: Long) {
                        val sec = ((millisUntilFinished + 999L) / 1000L).coerceAtLeast(1L)
                        posBtn.text = "继续使用 (${sec}s)"
                    }

                    override fun onFinish() {
                        posBtn.isEnabled = true
                        posBtn.text = "继续使用"
                        dialog.setCancelable(true)
                        posBtn.setOnClickListener { dialog.dismiss() }
                    }
                }.start()
            }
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
            Toast.makeText(context, "未找到可用的浏览器", Toast.LENGTH_SHORT).show()
        }
    }
}
