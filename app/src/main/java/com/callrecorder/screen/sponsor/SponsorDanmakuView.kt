package com.callrecorder.screen.sponsor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

data class SponsorMessageItem(
    val id: Long,
    val amountYuan: Double,
    val senderLabel: String,
    val content: String,
    val createdAt: Long
)

/**
 * Lightweight 2-lane horizontal danmaku strip for approved Afdian sponsor messages.
 * Zero external dependencies; auto-pauses when detached or toggled.
 */
class SponsorDanmakuView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class ActiveBullet(
        val text: String,
        val lane: Int,
        var x: Float,
        val width: Float,
        val speedPxPerSec: Float,
        val bgColor: Int,
        val strokeColor: Int
    )

    private val density = resources.displayMetrics.density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#065F46")
        textSize = 12.5f * density
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val rect = RectF()

    private val sourceMessages = mutableListOf<SponsorMessageItem>()
    private val activeBullets = mutableListOf<ActiveBullet>()
    private var nextMsgIdx = 0
    private var lastFrameMs = 0L
    private var isPaused = false

    private val laneColors = arrayOf(
        Pair(Color.argb(28, 16, 185, 129), Color.argb(95, 16, 185, 129)),
        Pair(Color.argb(26, 245, 158, 11), Color.argb(95, 217, 119, 6)),
        Pair(Color.argb(24, 236, 72, 153), Color.argb(90, 236, 72, 153))
    )

    fun setMessages(items: List<SponsorMessageItem>) {
        sourceMessages.clear()
        sourceMessages.addAll(items)
        activeBullets.clear()
        nextMsgIdx = 0
        lastFrameMs = SystemClock.uptimeMillis()
        if (width > 0 && sourceMessages.isNotEmpty()) {
            seedInitialBullets()
        }
        invalidate()
    }

    fun togglePaused(): Boolean {
        isPaused = !isPaused
        lastFrameMs = SystemClock.uptimeMillis()
        if (!isPaused) postInvalidateOnAnimation()
        return isPaused
    }

    fun isDanmakuPaused(): Boolean = isPaused

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && sourceMessages.isNotEmpty() && activeBullets.isEmpty()) {
            seedInitialBullets()
        }
    }

    private fun seedInitialBullets() {
        val lanes = 2
        for (lane in 0 until lanes) {
            if (sourceMessages.isEmpty()) break
            val startX = width * (0.18f + lane * 0.42f)
            spawnBullet(lane, startX)
        }
    }

    private fun formatBulletText(item: SponsorMessageItem): String {
        val yuan = if (item.amountYuan == item.amountYuan.toLong().toDouble()) {
            "¥${item.amountYuan.toLong()}"
        } else {
            String.format(java.util.Locale.US, "¥%.2f", item.amountYuan)
        }
        val clipped = if (item.content.length > 36) item.content.take(35) + "…" else item.content
        return "💬 $clipped · $yuan"
    }

    private fun spawnBullet(lane: Int, startX: Float) {
        if (sourceMessages.isEmpty()) return
        val item = sourceMessages[nextMsgIdx % sourceMessages.size]
        nextMsgIdx = (nextMsgIdx + 1) % sourceMessages.size
        val text = formatBulletText(item)
        val padH = 12f * density
        val pillW = textPaint.measureText(text) + padH * 2f
        val palette = laneColors[(item.id.toInt().coerceAtLeast(0) + lane) % laneColors.size]
        val speed = (46f + (lane * 8f) + ((item.id % 3) * 5f)) * density
        activeBullets.add(
            ActiveBullet(
                text = text,
                lane = lane,
                x = startX,
                width = pillW,
                speedPxPerSec = speed,
                bgColor = palette.first,
                strokeColor = palette.second
            )
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (sourceMessages.isEmpty() || width <= 0 || height <= 0) return

        val now = SystemClock.uptimeMillis()
        val dtSec = if (lastFrameMs == 0L || isPaused) 0f else ((now - lastFrameMs).coerceIn(0L, 64L) / 1000f)
        lastFrameMs = now

        val pillH = 28f * density
        val gap = 22f * density
        val laneTops = floatArrayOf(6f * density, 6f * density + pillH + 8f * density)
        val fm = textPaint.fontMetrics
        val textOffsetY = (pillH - (fm.descent - fm.ascent)) / 2f - fm.ascent

        val iter = activeBullets.iterator()
        while (iter.hasNext()) {
            val b = iter.next()
            b.x -= b.speedPxPerSec * dtSec
            if (b.x + b.width < -16f * density) {
                iter.remove()
                continue
            }
            val top = laneTops[b.lane.coerceIn(0, 1)]
            rect.set(b.x, top, b.x + b.width, top + pillH)
            bgPaint.color = b.bgColor
            strokePaint.color = b.strokeColor
            val radius = pillH / 2f
            canvas.drawRoundRect(rect, radius, radius, bgPaint)
            canvas.drawRoundRect(rect, radius, radius, strokePaint)
            canvas.drawText(b.text, b.x + 12f * density, top + textOffsetY, textPaint)
        }

        // Keep both lanes continuously filled without overlapping
        for (lane in 0..1) {
            val rightmost = activeBullets.filter { it.lane == lane }.maxOfOrNull { it.x + it.width }
            if (rightmost == null) {
                spawnBullet(lane, width.toFloat() + lane * 40f * density)
            } else if (rightmost < width - gap) {
                spawnBullet(lane, width.toFloat() + 12f * density)
            }
        }

        if (!isPaused && isAttachedToWindow && visibility == VISIBLE) {
            postInvalidateOnAnimation()
        }
    }
}
