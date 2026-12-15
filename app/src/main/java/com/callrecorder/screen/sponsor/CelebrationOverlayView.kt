package com.callrecorder.screen.sponsor

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Pure-Canvas lightweight celebration animation engine (zero Lottie/PNG/MP4 bloat).
 *
 * Escalates visually as cumulative sponsorship crosses ¥10 and every 2× multiplier:
 * - Level 0 (< ¥10, Candy/Bread): Colorful confetti rain + floating warm hearts
 * - Level 1 (¥10, Coffee / Lifetime): Dual golden side cannons + expanding shimmer rings
 * - Level 2 (¥20, 10×2): Multi-burst starlight fireworks + twinkling 4-point stars
 * - Level 3 (¥40, 10×4): Twilight neon glow + diagonal glowing meteor shower + aerial fireworks
 * - Level 4+ (¥80+, 10×8/16...): Galaxy supernova — 3D orbital star rings, rainbow shockwaves,
 *                                golden stardust waterfall & crown burst
 */
class CelebrationOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private enum class ParticleKind {
        CONFETTI, HEART, SPARK, STAR, METEOR, STARDUST
    }

    private data class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var gravity: Float,
        var drag: Float,
        var size: Float,
        var color: Int,
        var alpha: Float,
        var ageSec: Float,
        var lifeSec: Float,
        var rotation: Float,
        var rotSpeed: Float,
        val kind: ParticleKind
    )

    private data class Shockwave(
        val cx: Float,
        val cy: Float,
        var radius: Float,
        val maxRadius: Float,
        val color: Int,
        var ageSec: Float,
        val lifeSec: Float,
        val strokeWidth: Float
    )

    private val particles = mutableListOf<Particle>()
    private val shockwaves = mutableListOf<Shockwave>()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private var animator: ValueAnimator? = null
    private var level: Int = 0
    private var bannerTitle: String = ""
    private var bannerSubtitle: String = ""
    private var elapsedSec: Float = 0f
    private var durationSec: Float = 4.6f
    private var lastFrameNs: Long = 0L
    private var nextFireworkSec: Float = 0f
    private var nextMeteorSec: Float = 0f
    private var isPlaying: Boolean = false
    private var onFinished: (() -> Unit)? = null

    private val density get() = resources.displayMetrics.density

    init {
        visibility = GONE
        isClickable = true
        isFocusable = true
    }

    fun play(
        celebrationLevel: Int,
        title: String,
        subtitle: String,
        onComplete: (() -> Unit)? = null
    ) {
        stopInternal(invokeCallback = false)

        level = celebrationLevel.coerceAtLeast(0)
        bannerTitle = title
        bannerSubtitle = subtitle
        onFinished = onComplete
        elapsedSec = 0f
        durationSec = when {
            level >= 4 -> 5.8f
            level == 3 -> 5.2f
            level == 2 -> 4.8f
            else -> 4.2f
        }
        nextFireworkSec = 0.25f
        nextMeteorSec = 0.15f
        particles.clear()
        shockwaves.clear()

        visibility = VISIBLE
        alpha = 1f
        isPlaying = true
        lastFrameNs = System.nanoTime()

        post {
            if (!isPlaying) return@post
            seedInitialEffects()
            startAnimator()
        }
    }

    fun dismissNow() {
        stopInternal(invokeCallback = true)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isPlaying) return false
        if (event.action == MotionEvent.ACTION_UP && elapsedSec >= 1.1f) {
            dismissNow()
        }
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopInternal(invokeCallback = false)
    }

    private fun stopInternal(invokeCallback: Boolean) {
        isPlaying = false
        animator?.cancel()
        animator = null
        particles.clear()
        shockwaves.clear()
        visibility = GONE
        if (invokeCallback) {
            val cb = onFinished
            onFinished = null
            cb?.invoke()
        } else {
            onFinished = null
        }
    }

    private fun startAnimator() {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (durationSec * 1000L).toLong()
            interpolator = LinearInterpolator()
            addUpdateListener {
                val nowNs = System.nanoTime()
                val dt = ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastFrameNs = nowNs
                elapsedSec += dt
                stepSimulation(dt)
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (isPlaying) {
                        stopInternal(invokeCallback = true)
                    }
                }
            })
            start()
        }
    }

    private fun seedInitialEffects() {
        val w = width.toFloat().coerceAtLeast(360f)
        val h = height.toFloat().coerceAtLeast(640f)
        val d = density

        // Base confetti / hearts for all levels
        val confettiCount = when {
            level >= 4 -> 90
            level == 3 -> 75
            level == 2 -> 65
            level == 1 -> 80
            else -> 65
        }
        val palette = when {
            level >= 4 -> intArrayOf(0xFFFFD700.toInt(), 0xFFFF6EC7.toInt(), 0xFF38BDF8.toInt(), 0xFFA855F7.toInt(), 0xFF34D399.toInt(), 0xFFFFFFFF.toInt())
            level == 3 -> intArrayOf(0xFFFF4D6D.toInt(), 0xFF00F5D4.toInt(), 0xFFFEE440.toInt(), 0xFF9B5DE5.toInt(), 0xFF00BBF9.toInt())
            level == 2 -> intArrayOf(0xFFFDE047.toInt(), 0xFF38BDF8.toInt(), 0xFFF472B6.toInt(), 0xFF34D399.toInt(), 0xFFC084FC.toInt())
            level == 1 -> intArrayOf(0xFFFFD166.toInt(), 0xFF10B981.toInt(), 0xFFF59E0B.toInt(), 0xFFFEF08A.toInt(), 0xFF34D399.toInt())
            else -> intArrayOf(0xFFFF6B8B.toInt(), 0xFFFFD166.toInt(), 0xFF34D399.toInt(), 0xFF60A5FA.toInt(), 0xFFC084FC.toInt())
        }

        if (level == 0) {
            // Level 0: Confetti rain from top + gentle rising pixel hearts
            repeat(confettiCount) {
                particles.add(
                    Particle(
                        x = Random.nextFloat() * w,
                        y = -Random.nextFloat() * h * 0.45f,
                        vx = (Random.nextFloat() - 0.5f) * 90f * d,
                        vy = (130f + Random.nextFloat() * 170f) * d,
                        gravity = 90f * d,
                        drag = 0.992f,
                        size = (5f + Random.nextFloat() * 6f) * d,
                        color = palette.random(),
                        alpha = 1f,
                        ageSec = 0f,
                        lifeSec = 3.2f + Random.nextFloat() * 1.1f,
                        rotation = Random.nextFloat() * 360f,
                        rotSpeed = (Random.nextFloat() - 0.5f) * 320f,
                        kind = ParticleKind.CONFETTI
                    )
                )
            }
            repeat(18) {
                particles.add(
                    Particle(
                        x = w * (0.15f + Random.nextFloat() * 0.7f),
                        y = h * (0.58f + Random.nextFloat() * 0.35f),
                        vx = (Random.nextFloat() - 0.5f) * 45f * d,
                        vy = -(70f + Random.nextFloat() * 90f) * d,
                        gravity = -12f * d,
                        drag = 0.99f,
                        size = (7f + Random.nextFloat() * 6f) * d,
                        color = if (it % 2 == 0) 0xFFFF5E93.toInt() else 0xFFFF9EBB.toInt(),
                        alpha = 1f,
                        ageSec = 0f,
                        lifeSec = 2.6f + Random.nextFloat() * 1.2f,
                        rotation = 0f,
                        rotSpeed = 0f,
                        kind = ParticleKind.HEART
                    )
                )
            }
        } else {
            // Level 1+: Dual golden side cannons + shockwave
            spawnSideCannons(w, h, palette, confettiCount)
            shockwaves.add(
                Shockwave(
                    cx = w * 0.5f,
                    cy = h * 0.42f,
                    radius = 16f * d,
                    maxRadius = min(w, h) * 0.62f,
                    color = if (level >= 4) 0xFFFFD700.toInt() else 0xFF34D399.toInt(),
                    ageSec = 0f,
                    lifeSec = 1.25f,
                    strokeWidth = 4f * d
                )
            )
        }

        if (level >= 2) {
            // Immediate center starlight firework
            spawnFirework(w * 0.5f, h * 0.30f, palette, count = 42)
        }

        if (level >= 4) {
            // Supernova multi-ring shockwaves + golden stardust waterfall
            val ringColors = intArrayOf(0xFFFFD700.toInt(), 0xFFFF6EC7.toInt(), 0xFF38BDF8.toInt())
            ringColors.forEachIndexed { idx, col ->
                shockwaves.add(
                    Shockwave(
                        cx = w * 0.5f,
                        cy = h * 0.40f,
                        radius = (10f + idx * 24f) * d,
                        maxRadius = min(w, h) * (0.72f + idx * 0.12f),
                        color = col,
                        ageSec = -idx * 0.18f,
                        lifeSec = 1.6f,
                        strokeWidth = 5f * d
                    )
                )
            }
            val extraBurst = 60 + ((level - 4).coerceAtMost(4) * 20)
            repeat(extraBurst) {
                particles.add(
                    Particle(
                        x = Random.nextFloat() * w,
                        y = -Random.nextFloat() * h * 0.4f,
                        vx = (Random.nextFloat() - 0.5f) * 30f * d,
                        vy = (90f + Random.nextFloat() * 140f) * d,
                        gravity = 35f * d,
                        drag = 0.996f,
                        size = (2.5f + Random.nextFloat() * 4f) * d,
                        color = if (it % 3 == 0) 0xFFFFFFFF.toInt() else 0xFFFFD700.toInt(),
                        alpha = 1f,
                        ageSec = 0f,
                        lifeSec = 4.2f + Random.nextFloat() * 1.4f,
                        rotation = Random.nextFloat() * 360f,
                        rotSpeed = 140f,
                        kind = ParticleKind.STARDUST
                    )
                )
            }
        }
    }

    private fun spawnSideCannons(w: Float, h: Float, palette: IntArray, count: Int) {
        val d = density
        repeat(count) { idx ->
            val fromLeft = idx % 2 == 0
            val angleDeg = if (fromLeft) {
                -78f + Random.nextFloat() * 44f
            } else {
                -102f - Random.nextFloat() * 44f
            }
            val rad = angleDeg * PI / 180.0
            val speed = (360f + Random.nextFloat() * 340f) * d
            particles.add(
                Particle(
                    x = if (fromLeft) 12f * d else w - 12f * d,
                    y = h * (0.68f + Random.nextFloat() * 0.18f),
                    vx = (cos(rad) * speed).toFloat(),
                    vy = (sin(rad) * speed).toFloat(),
                    gravity = 420f * d,
                    drag = 0.982f,
                    size = (5f + Random.nextFloat() * 6f) * d,
                    color = palette.random(),
                    alpha = 1f,
                    ageSec = 0f,
                    lifeSec = 2.8f + Random.nextFloat() * 1.4f,
                    rotation = Random.nextFloat() * 360f,
                    rotSpeed = (Random.nextFloat() - 0.5f) * 420f,
                    kind = if (idx % 5 == 0) ParticleKind.STAR else ParticleKind.CONFETTI
                )
            )
        }
    }

    private fun spawnFirework(cx: Float, cy: Float, palette: IntArray, count: Int = 36) {
        val d = density
        val mainColor = palette.random()
        val accentColor = palette.random()
        shockwaves.add(
            Shockwave(
                cx = cx,
                cy = cy,
                radius = 4f * d,
                maxRadius = 110f * d,
                color = mainColor,
                ageSec = 0f,
                lifeSec = 0.7f,
                strokeWidth = 2.5f * d
            )
        )
        repeat(count) { i ->
            val angle = (2.0 * PI * i / count) + (Random.nextDouble() - 0.5) * 0.15
            val speed = (110f + Random.nextFloat() * 190f) * d
            particles.add(
                Particle(
                    x = cx,
                    y = cy,
                    vx = (cos(angle) * speed).toFloat(),
                    vy = (sin(angle) * speed).toFloat(),
                    gravity = 150f * d,
                    drag = 0.962f,
                    size = (3.5f + Random.nextFloat() * 4f) * d,
                    color = if (i % 3 == 0) accentColor else mainColor,
                    alpha = 1f,
                    ageSec = 0f,
                    lifeSec = 1.2f + Random.nextFloat() * 0.9f,
                    rotation = Random.nextFloat() * 360f,
                    rotSpeed = 180f,
                    kind = if (i % 4 == 0) ParticleKind.STAR else ParticleKind.SPARK
                )
            )
        }
    }

    private fun spawnMeteor(w: Float, h: Float) {
        val d = density
        val colors = intArrayOf(0xFF00F5D4.toInt(), 0xFFFFD700.toInt(), 0xFFFF6EC7.toInt(), 0xFF38BDF8.toInt())
        particles.add(
            Particle(
                x = w * (0.25f + Random.nextFloat() * 0.85f),
                y = -20f * d + Random.nextFloat() * h * 0.25f,
                vx = -(320f + Random.nextFloat() * 240f) * d,
                vy = (280f + Random.nextFloat() * 200f) * d,
                gravity = 30f * d,
                drag = 0.998f,
                size = (4.5f + Random.nextFloat() * 3.5f) * d,
                color = colors.random(),
                alpha = 1f,
                ageSec = 0f,
                lifeSec = 1.15f + Random.nextFloat() * 0.5f,
                rotation = 0f,
                rotSpeed = 0f,
                kind = ParticleKind.METEOR
            )
        )
    }

    private fun stepSimulation(dt: Float) {
        val w = width.toFloat().coerceAtLeast(360f)
        val h = height.toFloat().coerceAtLeast(640f)

        // Periodic fireworks for Level 2+
        if (level >= 2 && elapsedSec < durationSec - 1.2f && elapsedSec >= nextFireworkSec) {
            val palette = intArrayOf(0xFFFFD700.toInt(), 0xFF38BDF8.toInt(), 0xFFFF6EC7.toInt(), 0xFF34D399.toInt(), 0xFFA855F7.toInt())
            val bursts = if (level >= 4) 2 else 1
            repeat(bursts) {
                spawnFirework(
                    cx = w * (0.18f + Random.nextFloat() * 0.64f),
                    cy = h * (0.14f + Random.nextFloat() * 0.34f),
                    palette = palette,
                    count = if (level >= 4) 44 else 32
                )
            }
            nextFireworkSec = elapsedSec + when {
                level >= 4 -> 0.52f
                level == 3 -> 0.65f
                else -> 0.80f
            }
        }

        // Periodic diagonal meteor shower for Level 3+
        if (level >= 3 && elapsedSec < durationSec - 0.9f && elapsedSec >= nextMeteorSec) {
            repeat(if (level >= 4) 2 else 1) {
                spawnMeteor(w, h)
            }
            nextMeteorSec = elapsedSec + if (level >= 4) 0.16f else 0.24f
        }

        // Update particles
        val pIter = particles.iterator()
        while (pIter.hasNext()) {
            val p = pIter.next()
            p.ageSec += dt
            if (p.ageSec >= p.lifeSec) {
                pIter.remove()
                continue
            }
            p.vx *= p.drag
            p.vy = p.vy * p.drag + p.gravity * dt
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.rotation += p.rotSpeed * dt
            val progress = p.ageSec / p.lifeSec
            p.alpha = if (progress > 0.72f) ((1f - progress) / 0.28f).coerceIn(0f, 1f) else 1f
        }

        // Update shockwaves
        val sIter = shockwaves.iterator()
        while (sIter.hasNext()) {
            val s = sIter.next()
            s.ageSec += dt
            if (s.ageSec >= s.lifeSec) {
                sIter.remove()
            } else if (s.ageSec >= 0f) {
                val t = (s.ageSec / s.lifeSec).coerceIn(0f, 1f)
                val eased = 1f - (1f - t) * (1f - t)
                s.radius = s.maxRadius * eased
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isPlaying) return

        val w = width.toFloat()
        val h = height.toFloat()
        val d = density

        // Global fade-out in the final 0.55s
        val remain = durationSec - elapsedSec
        val globalAlpha = if (remain < 0.55f) (remain / 0.55f).coerceIn(0f, 1f) else 1f

        // 1. Atmospheric backdrop gradient (scales dramatically with level!)
        drawBackdrop(canvas, w, h, globalAlpha)

        // 2. Galaxy orbital star rings for Level 4+
        if (level >= 4) {
            drawGalaxyRings(canvas, w * 0.5f, h * 0.42f, min(w, h) * 0.38f, globalAlpha)
        }

        // 3. Expanding shockwaves
        for (s in shockwaves) {
            if (s.ageSec < 0f) continue
            val t = (s.ageSec / s.lifeSec).coerceIn(0f, 1f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = s.strokeWidth * (1f - t * 0.6f)
            paint.color = s.color
            paint.alpha = ((1f - t) * 210 * globalAlpha).toInt().coerceIn(0, 255)
            canvas.drawCircle(s.cx, s.cy, s.radius, paint)
        }
        paint.style = Paint.Style.FILL

        // 4. Particles
        for (p in particles) {
            val a = (p.alpha * 255 * globalAlpha).toInt().coerceIn(0, 255)
            if (a <= 0) continue
            paint.color = p.color
            paint.alpha = a

            when (p.kind) {
                ParticleKind.CONFETTI -> {
                    canvas.save()
                    canvas.translate(p.x, p.y)
                    canvas.rotate(p.rotation)
                    val halfW = p.size * 0.55f
                    val halfH = p.size * 0.30f
                    canvas.drawRect(-halfW, -halfH, halfW, halfH, paint)
                    canvas.restore()
                }
                ParticleKind.HEART -> {
                    drawHeart(canvas, p.x, p.y, p.size)
                }
                ParticleKind.SPARK -> {
                    canvas.drawCircle(p.x, p.y, p.size * 0.5f, paint)
                    // Short glowing tail
                    paint.strokeWidth = p.size * 0.45f
                    paint.alpha = (a * 0.45f).toInt()
                    canvas.drawLine(p.x, p.y, p.x - p.vx * 0.035f, p.y - p.vy * 0.035f, paint)
                }
                ParticleKind.STAR, ParticleKind.STARDUST -> {
                    val twinkle = (0.65f + 0.35f * sin(elapsedSec * 12f + p.rotation)).toFloat()
                    paint.alpha = (a * twinkle).toInt().coerceIn(0, 255)
                    drawFourPointStar(canvas, p.x, p.y, p.size * 0.85f, p.rotation)
                }
                ParticleKind.METEOR -> {
                    paint.strokeWidth = p.size * 0.65f
                    paint.strokeCap = Paint.Cap.ROUND
                    paint.alpha = (a * 0.42f).toInt()
                    canvas.drawLine(p.x, p.y, p.x - p.vx * 0.14f, p.y - p.vy * 0.14f, paint)
                    paint.alpha = a
                    canvas.drawCircle(p.x, p.y, p.size * 0.65f, paint)
                    paint.color = Color.WHITE
                    paint.alpha = a
                    canvas.drawCircle(p.x, p.y, p.size * 0.32f, paint)
                }
            }
        }

        // 5. Center Celebratory Banner Card
        drawBannerCard(canvas, w, h, d, globalAlpha)
    }

    private fun drawBackdrop(canvas: Canvas, w: Float, h: Float, globalAlpha: Float) {
        val bgAlpha = when {
            level >= 4 -> (205 * globalAlpha).toInt()
            level == 3 -> (185 * globalAlpha).toInt()
            level == 2 -> (155 * globalAlpha).toInt()
            level == 1 -> (130 * globalAlpha).toInt()
            else -> (110 * globalAlpha).toInt()
        }.coerceIn(0, 255)

        val centerColor = when {
            level >= 4 -> Color.argb(bgAlpha, 45, 16, 82)
            level == 3 -> Color.argb(bgAlpha, 30, 18, 66)
            level == 2 -> Color.argb(bgAlpha, 15, 28, 56)
            level == 1 -> Color.argb(bgAlpha, 16, 48, 38)
            else -> Color.argb(bgAlpha, 22, 24, 32)
        }
        val edgeColor = Color.argb((bgAlpha * 0.88f).toInt(), 8, 10, 18)

        paint.shader = RadialGradient(
            w * 0.5f, h * 0.42f, min(w, h) * 0.85f,
            centerColor, edgeColor, Shader.TileMode.CLAMP
        )
        paint.alpha = 255
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
    }

    private fun drawGalaxyRings(canvas: Canvas, cx: Float, cy: Float, radius: Float, globalAlpha: Float) {
        val d = density
        val ringCount = 2 + (level - 4).coerceIn(0, 2)
        for (rIdx in 0 until ringCount) {
            val tilt = if (rIdx % 2 == 0) 0.38f else -0.34f
            val rotAngle = elapsedSec * (55f + rIdx * 28f) * (if (rIdx % 2 == 0) 1f else -1f)
            val rx = radius * (0.85f + rIdx * 0.16f)
            val ry = rx * 0.34f

            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(tilt * 60f)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f * d
            paint.color = if (rIdx % 2 == 0) 0xFFFFD700.toInt() else 0xFF38BDF8.toInt()
            paint.alpha = (95 * globalAlpha).toInt().coerceIn(0, 255)
            canvas.drawOval(RectF(-rx, -ry, rx, ry), paint)

            paint.style = Paint.Style.FILL
            val starDots = 16
            for (i in 0 until starDots) {
                val theta = (rotAngle * PI / 180.0) + (2.0 * PI * i / starDots)
                val sx = (cos(theta) * rx).toFloat()
                val sy = (sin(theta) * ry).toFloat()
                paint.color = if (i % 2 == 0) 0xFFFFF3B0.toInt() else 0xFFFF6EC7.toInt()
                paint.alpha = (220 * globalAlpha).toInt().coerceIn(0, 255)
                canvas.drawCircle(sx, sy, (2.2f + (i % 3)) * d, paint)
            }
            canvas.restore()
        }
    }

    private fun drawHeart(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        val path = Path()
        val s = size * 0.5f
        path.moveTo(cx, cy + s * 0.8f)
        path.cubicTo(cx - s * 1.3f, cy + s * 0.1f, cx - s * 1.1f, cy - s * 0.9f, cx, cy - s * 0.25f)
        path.cubicTo(cx + s * 1.1f, cy - s * 0.9f, cx + s * 1.3f, cy + s * 0.1f, cx, cy + s * 0.8f)
        path.close()
        canvas.drawPath(path, paint)
    }

    private fun drawFourPointStar(canvas: Canvas, cx: Float, cy: Float, r: Float, rotDeg: Float) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(rotDeg)
        val inner = r * 0.28f
        val path = Path().apply {
            moveTo(0f, -r)
            lineTo(inner, -inner)
            lineTo(r, 0f)
            lineTo(inner, inner)
            lineTo(0f, r)
            lineTo(-inner, inner)
            lineTo(-r, 0f)
            lineTo(-inner, -inner)
            close()
        }
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    private fun drawBannerCard(canvas: Canvas, w: Float, h: Float, d: Float, globalAlpha: Float) {
        // Elastic pop-in scale in first 0.35s
        val popT = (elapsedSec / 0.35f).coerceIn(0f, 1f)
        val scale = if (popT < 1f) {
            val overshoot = 1f + 0.14f * sin(popT * PI).toFloat()
            (0.6f + 0.4f * popT) * overshoot
        } else {
            1f
        }

        val cardW = min(w * 0.84f, 340f * d)
        val cardH = 148f * d
        val cx = w * 0.5f
        val cy = h * 0.45f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(scale, scale)

        val rect = RectF(-cardW / 2f, -cardH / 2f, cardW / 2f, cardH / 2f)
        cardPaint.color = when {
            level >= 4 -> Color.argb((235 * globalAlpha).toInt(), 32, 16, 62)
            level == 3 -> Color.argb((235 * globalAlpha).toInt(), 24, 20, 52)
            level == 2 -> Color.argb((235 * globalAlpha).toInt(), 18, 30, 54)
            level == 1 -> Color.argb((235 * globalAlpha).toInt(), 14, 44, 34)
            else -> Color.argb((235 * globalAlpha).toInt(), 28, 32, 42)
        }
        canvas.drawRoundRect(rect, 22f * d, 22f * d, cardPaint)

        cardBorderPaint.strokeWidth = (if (level >= 4) 2.8f else 2f) * d
        cardBorderPaint.color = when {
            level >= 4 -> 0xFFFFD700.toInt()
            level == 3 -> 0xFFFF6EC7.toInt()
            level == 2 -> 0xFF38BDF8.toInt()
            level == 1 -> 0xFF34D399.toInt()
            else -> 0xFFFF8FA3.toInt()
        }
        cardBorderPaint.alpha = (230 * globalAlpha).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(rect, 22f * d, 22f * d, cardBorderPaint)

        // Badge emoji/tier tag
        textPaint.textSize = 20f * d
        textPaint.color = if (level >= 1) 0xFFFFE066.toInt() else 0xFFFFFFFF.toInt()
        textPaint.alpha = (255 * globalAlpha).toInt().coerceIn(0, 255)
        canvas.drawText(bannerTitle, 0f, -16f * d, textPaint)

        // Subtitle (supports 1-2 lines separated by \n)
        subTextPaint.textSize = 13.5f * d
        subTextPaint.color = 0xFFE2E8F0.toInt()
        subTextPaint.alpha = (235 * globalAlpha).toInt().coerceIn(0, 255)
        val lines = bannerSubtitle.split("\n")
        lines.forEachIndexed { idx, line ->
            canvas.drawText(line, 0f, (14f + idx * 19f) * d, subTextPaint)
        }

        if (elapsedSec >= 1.1f) {
            hintTextPaint.textSize = 11.5f * d
            hintTextPaint.color = 0xFF94A3B8.toInt()
            hintTextPaint.alpha = (195 * globalAlpha).toInt().coerceIn(0, 255)
            canvas.drawText("轻触屏幕任意位置继续", 0f, cardH / 2f - 14f * d, hintTextPaint)
        }

        canvas.restore()
    }
}
