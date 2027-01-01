package com.callrecorder.screen.sponsor

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import com.callrecorder.screen.i18n.tr
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Pure-Canvas 6-tier escalating celebration animation engine (zero Lottie/PNG/MP4 bloat).
 * Each tier has a distinct visual theme, choreography, and atmosphere:
 *
 * - Lv.0 (< ¥10 · 甜蜜糖果派对): Pastel floating balloons with strings, bouncing pixel candies,
 *   rising hearts, and joyful twisting ribbon confetti rain.
 * - Lv.1 (¥10 · 黄金咖啡时光): Rotating golden sunburst rays, warm rising coffee-aroma swirls,
 *   dual champagne confetti cannons, and spinning gold coins.
 * - Lv.2 (¥20, 10×2 · 极光霓虹烟花盛典): Shimmering Aurora Borealis wave ribbon across night sky,
 *   launching firework rockets that streak up & burst into dual-ring chrysanthemum + willow fireworks.
 * - Lv.3 (¥40, 10×4 · 雷电炽焰流星风暴): Crackling cyan/gold electric lightning arcs,
 *   dense neon meteor shower with comet tails, spiraling phoenix embers, and plasma shockwaves.
 * - Lv.4 (¥80, 10×8 · 皇冠银河超新星): Floating animated Golden Crown above the banner,
 *   triple 3D-tilted rotating planetary star rings, rainbow shockwaves, and gold stardust waterfall.
 * - Lv.5+ (¥160+, 10×16 · 曲速星门宇宙传奇): Hyperspace warp starfield streaks, kaleidoscopic
 *   mandala bloom behind the Golden Crown, twin helix aurora beams, and continuous supernova bursts.
 */
class CelebrationOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private enum class ParticleKind {
        CONFETTI, HEART, BALLOON, CANDY, COIN, STEAM,
        SPARK, WILLOW, STAR, METEOR, EMBER, STARDUST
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
        var secondaryColor: Int = Color.WHITE,
        var alpha: Float = 1f,
        var ageSec: Float = 0f,
        var lifeSec: Float = 3f,
        var rotation: Float = 0f,
        var rotSpeed: Float = 0f,
        var phase: Float = 0f,
        val kind: ParticleKind
    )

    private data class FireworkRocket(
        var x: Float,
        var y: Float,
        val vx: Float,
        val vy: Float,
        val targetY: Float,
        val primaryColor: Int,
        val secondaryColor: Int,
        val isWillow: Boolean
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

    private data class WarpStar(
        var angle: Float,
        var dist: Float,
        var speed: Float,
        val color: Int
    )

    private val particles = mutableListOf<Particle>()
    private val rockets = mutableListOf<FireworkRocket>()
    private val shockwaves = mutableListOf<Shockwave>()
    private val warpStars = mutableListOf<WarpStar>()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private var animator: ValueAnimator? = null
    private var level: Int = 0
    private var bannerTitle: String = ""
    private var bannerSubtitle: String = ""
    private var tapHintText: String = ""
    private var elapsedSec: Float = 0f
    private var durationSec: Float = 4.6f
    private var lastFrameNs: Long = 0L
    private var nextEventSec: Float = 0f
    private var nextSecondarySec: Float = 0f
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
        tapHintText = context.tr("轻触屏幕任意位置继续", "Tap anywhere to continue", "輕觸螢幕任意位置繼續")
        onFinished = onComplete
        elapsedSec = 0f
        durationSec = when {
            level >= 5 -> 6.4f
            level == 4 -> 5.8f
            level == 3 -> 5.4f
            level == 2 -> 5.2f
            level == 1 -> 4.6f
            else -> 4.3f
        }
        nextEventSec = 0.2f
        nextSecondarySec = 0.15f
        particles.clear()
        rockets.clear()
        shockwaves.clear()
        warpStars.clear()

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
        if (event.action == MotionEvent.ACTION_UP && elapsedSec >= 1.0f) {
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
        rockets.clear()
        shockwaves.clear()
        warpStars.clear()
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
                    if (isPlaying) stopInternal(invokeCallback = true)
                }
            })
            start()
        }
    }

    private fun seedInitialEffects() {
        val w = width.toFloat().coerceAtLeast(360f)
        val h = height.toFloat().coerceAtLeast(640f)
        val d = density

        when {
            level == 0 -> {
                // Lv.0: Pastel Candy Party (balloons + wrapped candies + hearts + pastel confetti)
                val candyPalette = intArrayOf(0xFFFF6B9D.toInt(), 0xFFFFB703.toInt(), 0xFF60D394.toInt(), 0xFF70D6FF.toInt(), 0xFFC77DFF.toInt())
                repeat(55) {
                    particles.add(
                        Particle(
                            x = Random.nextFloat() * w,
                            y = -Random.nextFloat() * h * 0.45f,
                            vx = (Random.nextFloat() - 0.5f) * 80f * d,
                            vy = (120f + Random.nextFloat() * 150f) * d,
                            gravity = 70f * d,
                            drag = 0.992f,
                            size = (5f + Random.nextFloat() * 6f) * d,
                            color = candyPalette.random(),
                            lifeSec = 3.2f + Random.nextFloat() * 1.1f,
                            rotation = Random.nextFloat() * 360f,
                            rotSpeed = (Random.nextFloat() - 0.5f) * 320f,
                            kind = ParticleKind.CONFETTI
                        )
                    )
                }
                // Cute floating balloons rising from bottom
                repeat(12) {
                    particles.add(
                        Particle(
                            x = w * (0.08f + Random.nextFloat() * 0.84f),
                            y = h + Random.nextFloat() * h * 0.35f,
                            vx = (Random.nextFloat() - 0.5f) * 28f * d,
                            vy = -(130f + Random.nextFloat() * 110f) * d,
                            gravity = -18f * d,
                            drag = 0.995f,
                            size = (15f + Random.nextFloat() * 9f) * d,
                            color = candyPalette.random(),
                            lifeSec = 3.8f + Random.nextFloat() * 0.9f,
                            phase = Random.nextFloat() * 6.28f,
                            kind = ParticleKind.BALLOON
                        )
                    )
                }
                // Bouncing wrapped candies & floating hearts
                repeat(14) {
                    val col = candyPalette.random()
                    particles.add(
                        Particle(
                            x = w * (0.12f + Random.nextFloat() * 0.76f),
                            y = h * (0.55f + Random.nextFloat() * 0.32f),
                            vx = (Random.nextFloat() - 0.5f) * 140f * d,
                            vy = -(180f + Random.nextFloat() * 170f) * d,
                            gravity = 260f * d,
                            drag = 0.99f,
                            size = (9f + Random.nextFloat() * 5f) * d,
                            color = col,
                            secondaryColor = Color.WHITE,
                            lifeSec = 2.8f + Random.nextFloat() * 1.1f,
                            rotation = Random.nextFloat() * 360f,
                            rotSpeed = (Random.nextFloat() - 0.5f) * 240f,
                            kind = if (it % 2 == 0) ParticleKind.CANDY else ParticleKind.HEART
                        )
                    )
                }
            }

            level == 1 -> {
                // Lv.1: Golden Coffee Time (sunburst + dual gold cannons + spinning gold coins + coffee aroma steam)
                val goldPalette = intArrayOf(0xFFFFD166.toInt(), 0xFF10B981.toInt(), 0xFFF59E0B.toInt(), 0xFFFEF08A.toInt(), 0xFF34D399.toInt())
                spawnSideCannons(w, h, goldPalette, 72)
                // Spinning gold coins bursting upward
                repeat(24) {
                    val angle = (-125f + Random.nextFloat() * 70f) * PI / 180.0
                    val speed = (280f + Random.nextFloat() * 260f) * d
                    particles.add(
                        Particle(
                            x = w * 0.5f + (Random.nextFloat() - 0.5f) * 90f * d,
                            y = h * 0.72f,
                            vx = (cos(angle) * speed).toFloat(),
                            vy = (sin(angle) * speed).toFloat(),
                            gravity = 420f * d,
                            drag = 0.988f,
                            size = (8f + Random.nextFloat() * 4f) * d,
                            color = 0xFFFFD700.toInt(),
                            secondaryColor = 0xFFF59E0B.toInt(),
                            lifeSec = 3.2f + Random.nextFloat() * 1.1f,
                            rotation = Random.nextFloat() * 360f,
                            rotSpeed = 320f + Random.nextFloat() * 220f,
                            kind = ParticleKind.COIN
                        )
                    )
                }
                // Warm rising coffee aroma curls
                repeat(14) {
                    particles.add(
                        Particle(
                            x = w * (0.18f + Random.nextFloat() * 0.64f),
                            y = h * (0.65f + Random.nextFloat() * 0.3f),
                            vx = 0f,
                            vy = -(55f + Random.nextFloat() * 45f) * d,
                            gravity = -5f * d,
                            drag = 0.996f,
                            size = (18f + Random.nextFloat() * 14f) * d,
                            color = 0xFFFEF3C7.toInt(),
                            lifeSec = 3.2f + Random.nextFloat() * 1.2f,
                            phase = Random.nextFloat() * 6.28f,
                            kind = ParticleKind.STEAM
                        )
                    )
                }
                shockwaves.add(Shockwave(w * 0.5f, h * 0.45f, 16f * d, min(w, h) * 0.62f, 0xFFFFD166.toInt(), 0f, 1.3f, 4.5f * d))
            }

            level == 2 -> {
                // Lv.2: Aurora & Neon Launching Fireworks Festival
                spawnFireworkRocket(w, h)
                spawnFireworkRocket(w, h)
                // Background twinkling starfield
                repeat(45) {
                    particles.add(
                        Particle(
                            x = Random.nextFloat() * w,
                            y = Random.nextFloat() * h * 0.72f,
                            vx = 0f,
                            vy = 0f,
                            gravity = 0f,
                            drag = 1f,
                            size = (2.5f + Random.nextFloat() * 3.5f) * d,
                            color = if (it % 3 == 0) 0xFF7DD3FC.toInt() else 0xFFFFFFFF.toInt(),
                            lifeSec = durationSec,
                            rotation = Random.nextFloat() * 360f,
                            rotSpeed = 12f,
                            phase = Random.nextFloat() * 6.28f,
                            kind = ParticleKind.STAR
                        )
                    )
                }
            }

            level == 3 -> {
                // Lv.3: Electric Lightning & Fiery Meteor Storm
                repeat(5) { spawnMeteor(w, h) }
                // Rising spiral phoenix embers
                repeat(65) {
                    val col = intArrayOf(0xFFFF4D6D.toInt(), 0xFFFF9E00.toInt(), 0xFFFEE440.toInt(), 0xFF00F5D4.toInt()).random()
                    particles.add(
                        Particle(
                            x = Random.nextFloat() * w,
                            y = h * (0.4f + Random.nextFloat() * 0.65f),
                            vx = (Random.nextFloat() - 0.5f) * 70f * d,
                            vy = -(90f + Random.nextFloat() * 150f) * d,
                            gravity = -18f * d,
                            drag = 0.992f,
                            size = (3.5f + Random.nextFloat() * 4.5f) * d,
                            color = col,
                            lifeSec = 2.6f + Random.nextFloat() * 2.2f,
                            phase = Random.nextFloat() * 6.28f,
                            kind = ParticleKind.EMBER
                        )
                    )
                }
                shockwaves.add(Shockwave(w * 0.5f, h * 0.45f, 12f * d, min(w, h) * 0.68f, 0xFF00F5D4.toInt(), 0f, 1.1f, 4f * d))
                shockwaves.add(Shockwave(w * 0.5f, h * 0.45f, 24f * d, min(w, h) * 0.78f, 0xFFFF4D6D.toInt(), -0.2f, 1.3f, 3.5f * d))
            }

            level == 4 -> {
                // Lv.4: Crown Galaxy Supernova
                val rainbow = intArrayOf(0xFFFFD700.toInt(), 0xFFFF6EC7.toInt(), 0xFF38BDF8.toInt(), 0xFFA855F7.toInt())
                rainbow.forEachIndexed { idx, col ->
                    shockwaves.add(
                        Shockwave(w * 0.5f, h * 0.42f, (8f + idx * 20f) * d, min(w, h) * (0.68f + idx * 0.1f), col, -idx * 0.18f, 1.55f, 5f * d)
                    )
                }
                spawnSideCannons(w, h, rainbow, 64)
                // Golden stardust waterfall
                repeat(90) {
                    particles.add(
                        Particle(
                            x = Random.nextFloat() * w,
                            y = -Random.nextFloat() * h * 0.5f,
                            vx = (Random.nextFloat() - 0.5f) * 26f * d,
                            vy = (85f + Random.nextFloat() * 145f) * d,
                            gravity = 28f * d,
                            drag = 0.996f,
                            size = (2.8f + Random.nextFloat() * 4.2f) * d,
                            color = if (it % 3 == 0) 0xFFFFFFFF.toInt() else 0xFFFFD700.toInt(),
                            lifeSec = 4.4f + Random.nextFloat() * 1.4f,
                            rotation = Random.nextFloat() * 360f,
                            rotSpeed = 140f,
                            kind = ParticleKind.STARDUST
                        )
                    )
                }
                spawnFireworkBurst(w * 0.5f, h * 0.25f, rainbow, count = 48, isWillow = true)
            }

            else -> {
                // Lv.5+: Cosmic Warp Gate Legend (hyperspace warp stars + mandala + helix beams + crown + bursts)
                val cosmicColors = intArrayOf(0xFFFFD700.toInt(), 0xFF00F5D4.toInt(), 0xFFFF6EC7.toInt(), 0xFF38BDF8.toInt(), 0xFFC084FC.toInt(), 0xFFFFFFFF.toInt())
                repeat(85) {
                    warpStars.add(
                        WarpStar(
                            angle = Random.nextFloat() * (2f * PI.toFloat()),
                            dist = (12f + Random.nextFloat() * min(w, h) * 0.55f),
                            speed = (240f + Random.nextFloat() * 380f) * d,
                            color = cosmicColors.random()
                        )
                    )
                }
                cosmicColors.take(4).forEachIndexed { idx, col ->
                    shockwaves.add(
                        Shockwave(w * 0.5f, h * 0.44f, (10f + idx * 18f) * d, min(w, h) * (0.75f + idx * 0.1f), col, -idx * 0.16f, 1.65f, 5.5f * d)
                    )
                }
                spawnSideCannons(w, h, cosmicColors, 80)
                repeat(80) {
                    particles.add(
                        Particle(
                            x = Random.nextFloat() * w,
                            y = -Random.nextFloat() * h * 0.45f,
                            vx = (Random.nextFloat() - 0.5f) * 35f * d,
                            vy = (95f + Random.nextFloat() * 165f) * d,
                            gravity = 24f * d,
                            drag = 0.996f,
                            size = (3f + Random.nextFloat() * 4.5f) * d,
                            color = cosmicColors.random(),
                            lifeSec = 4.8f + Random.nextFloat() * 1.5f,
                            rotation = Random.nextFloat() * 360f,
                            rotSpeed = 160f,
                            kind = ParticleKind.STARDUST
                        )
                    )
                }
            }
        }
    }

    private fun spawnSideCannons(w: Float, h: Float, palette: IntArray, count: Int) {
        val d = density
        repeat(count) { idx ->
            val fromLeft = idx % 2 == 0
            val angleDeg = if (fromLeft) -78f + Random.nextFloat() * 44f else -102f - Random.nextFloat() * 44f
            val rad = angleDeg * PI / 180.0
            val speed = (360f + Random.nextFloat() * 340f) * d
            particles.add(
                Particle(
                    x = if (fromLeft) 12f * d else w - 12f * d,
                    y = h * (0.68f + Random.nextFloat() * 0.18f),
                    vx = (cos(rad) * speed).toFloat(),
                    vy = (sin(rad) * speed).toFloat(),
                    gravity = 410f * d,
                    drag = 0.982f,
                    size = (5f + Random.nextFloat() * 6f) * d,
                    color = palette.random(),
                    lifeSec = 2.8f + Random.nextFloat() * 1.4f,
                    rotation = Random.nextFloat() * 360f,
                    rotSpeed = (Random.nextFloat() - 0.5f) * 420f,
                    kind = if (idx % 5 == 0) ParticleKind.STAR else ParticleKind.CONFETTI
                )
            )
        }
    }

    private fun spawnFireworkRocket(w: Float, h: Float) {
        val d = density
        val palette = intArrayOf(0xFFFFD700.toInt(), 0xFF38BDF8.toInt(), 0xFFFF6EC7.toInt(), 0xFF34D399.toInt(), 0xFFC084FC.toInt(), 0xFFFF595E.toInt())
        val startX = w * (0.16f + Random.nextFloat() * 0.68f)
        rockets.add(
            FireworkRocket(
                x = startX,
                y = h + 12f * d,
                vx = (Random.nextFloat() - 0.5f) * 50f * d,
                vy = -(560f + Random.nextFloat() * 180f) * d,
                targetY = h * (0.13f + Random.nextFloat() * 0.25f),
                primaryColor = palette.random(),
                secondaryColor = palette.random(),
                isWillow = Random.nextBoolean()
            )
        )
    }

    private fun spawnFireworkBurst(cx: Float, cy: Float, palette: IntArray, count: Int = 42, isWillow: Boolean = false) {
        val d = density
        val mainColor = palette.random()
        val accentColor = palette.random()
        shockwaves.add(Shockwave(cx, cy, 4f * d, 115f * d, mainColor, 0f, 0.72f, 2.8f * d))
        // Outer ring
        repeat(count) { i ->
            val angle = (2.0 * PI * i / count) + (Random.nextDouble() - 0.5) * 0.14
            val speed = (if (isWillow) 95f + Random.nextFloat() * 155f else 125f + Random.nextFloat() * 185f) * d
            particles.add(
                Particle(
                    x = cx,
                    y = cy,
                    vx = (cos(angle) * speed).toFloat(),
                    vy = (sin(angle) * speed).toFloat(),
                    gravity = if (isWillow) 210f * d else 135f * d,
                    drag = if (isWillow) 0.956f else 0.964f,
                    size = (3.2f + Random.nextFloat() * 3.8f) * d,
                    color = if (i % 3 == 0) accentColor else mainColor,
                    lifeSec = if (isWillow) 1.7f + Random.nextFloat() * 0.8f else 1.25f + Random.nextFloat() * 0.7f,
                    rotation = Random.nextFloat() * 360f,
                    rotSpeed = 180f,
                    kind = if (isWillow) ParticleKind.WILLOW else if (i % 4 == 0) ParticleKind.STAR else ParticleKind.SPARK
                )
            )
        }
        // Inner contrasting chrysanthemum ring
        repeat(count / 2) { i ->
            val angle = (2.0 * PI * i / (count / 2))
            val speed = (55f + Random.nextFloat() * 60f) * d
            particles.add(
                Particle(
                    x = cx,
                    y = cy,
                    vx = (cos(angle) * speed).toFloat(),
                    vy = (sin(angle) * speed).toFloat(),
                    gravity = 110f * d,
                    drag = 0.96f,
                    size = (3f + Random.nextFloat() * 2.5f) * d,
                    color = 0xFFFFFFFF.toInt(),
                    lifeSec = 0.95f + Random.nextFloat() * 0.45f,
                    kind = ParticleKind.SPARK
                )
            )
        }
    }

    private fun spawnMeteor(w: Float, h: Float) {
        val d = density
        val colors = intArrayOf(0xFF00F5D4.toInt(), 0xFFFFD700.toInt(), 0xFFFF4D6D.toInt(), 0xFF38BDF8.toInt(), 0xFFFF9E00.toInt())
        particles.add(
            Particle(
                x = w * (0.20f + Random.nextFloat() * 0.95f),
                y = -20f * d + Random.nextFloat() * h * 0.30f,
                vx = -(360f + Random.nextFloat() * 260f) * d,
                vy = (300f + Random.nextFloat() * 220f) * d,
                gravity = 35f * d,
                drag = 0.998f,
                size = (4.8f + Random.nextFloat() * 3.8f) * d,
                color = colors.random(),
                lifeSec = 1.15f + Random.nextFloat() * 0.55f,
                kind = ParticleKind.METEOR
            )
        )
    }

    private fun stepSimulation(dt: Float) {
        val w = width.toFloat().coerceAtLeast(360f)
        val h = height.toFloat().coerceAtLeast(640f)
        val d = density

        // Tier-specific ongoing choreography
        if (elapsedSec < durationSec - 1.1f) {
            when {
                level == 2 && elapsedSec >= nextEventSec -> {
                    spawnFireworkRocket(w, h)
                    if (Random.nextBoolean()) spawnFireworkRocket(w, h)
                    nextEventSec = elapsedSec + 0.65f
                }
                level == 3 && elapsedSec >= nextEventSec -> {
                    repeat(2) { spawnMeteor(w, h) }
                    nextEventSec = elapsedSec + 0.22f
                }
                level == 3 && elapsedSec >= nextSecondarySec -> {
                    val palette = intArrayOf(0xFFFF4D6D.toInt(), 0xFF00F5D4.toInt(), 0xFFFEE440.toInt())
                    spawnFireworkBurst(w * (0.18f + Random.nextFloat() * 0.64f), h * (0.15f + Random.nextFloat() * 0.26f), palette, 34, false)
                    nextSecondarySec = elapsedSec + 0.85f
                }
                level >= 4 && elapsedSec >= nextEventSec -> {
                    val palette = intArrayOf(0xFFFFD700.toInt(), 0xFFFF6EC7.toInt(), 0xFF38BDF8.toInt(), 0xFF00F5D4.toInt(), 0xFFA855F7.toInt())
                    spawnFireworkBurst(
                        w * (0.16f + Random.nextFloat() * 0.68f),
                        h * (0.12f + Random.nextFloat() * 0.30f),
                        palette,
                        count = if (level >= 5) 50 else 40,
                        isWillow = Random.nextBoolean()
                    )
                    nextEventSec = elapsedSec + if (level >= 5) 0.48f else 0.62f
                }
                level >= 4 && elapsedSec >= nextSecondarySec -> {
                    spawnMeteor(w, h)
                    nextSecondarySec = elapsedSec + if (level >= 5) 0.16f else 0.28f
                }
            }
        }

        // Advance firework rockets & detonate at target altitude
        val rIter = rockets.iterator()
        while (rIter.hasNext()) {
            val r = rIter.next()
            r.x += r.vx * dt
            r.y += r.vy * dt
            // Trailing launch spark
            particles.add(
                Particle(
                    x = r.x + (Random.nextFloat() - 0.5f) * 3f * d,
                    y = r.y,
                    vx = (Random.nextFloat() - 0.5f) * 20f * d,
                    vy = 40f * d,
                    gravity = 80f * d,
                    drag = 0.96f,
                    size = 2.6f * d,
                    color = 0xFFFFE599.toInt(),
                    lifeSec = 0.32f,
                    kind = ParticleKind.SPARK
                )
            )
            if (r.y <= r.targetY) {
                spawnFireworkBurst(r.x, r.y, intArrayOf(r.primaryColor, r.secondaryColor), count = 44, isWillow = r.isWillow)
                rIter.remove()
            }
        }

        // Advance hyperspace warp stars (Lv.5+)
        val maxWarp = min(w, h) * 0.88f
        for (ws in warpStars) {
            ws.dist += ws.speed * dt
            ws.speed *= (1f + 0.65f * dt)
            if (ws.dist > maxWarp) {
                ws.dist = 10f * d + Random.nextFloat() * 30f * d
                ws.speed = (220f + Random.nextFloat() * 320f) * d
                ws.angle = Random.nextFloat() * (2f * PI.toFloat())
            }
        }

        // Advance particles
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
            if (p.kind == ParticleKind.BALLOON || p.kind == ParticleKind.STEAM || p.kind == ParticleKind.EMBER) {
                p.x += sin(elapsedSec * 3.5f + p.phase).toFloat() * 38f * d * dt
            }
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.rotation += p.rotSpeed * dt
            val progress = p.ageSec / p.lifeSec
            p.alpha = if (progress > 0.72f) ((1f - progress) / 0.28f).coerceIn(0f, 1f) else 1f
        }

        // Advance shockwaves
        val sIter = shockwaves.iterator()
        while (sIter.hasNext()) {
            val s = sIter.next()
            s.ageSec += dt
            if (s.ageSec >= s.lifeSec) {
                sIter.remove()
            } else if (s.ageSec >= 0f) {
                val t = (s.ageSec / s.lifeSec).coerceIn(0f, 1f)
                s.radius = s.maxRadius * (1f - (1f - t) * (1f - t))
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isPlaying) return

        val w = width.toFloat()
        val h = height.toFloat()
        val d = density
        val remain = durationSec - elapsedSec
        val globalAlpha = if (remain < 0.55f) (remain / 0.55f).coerceIn(0f, 1f) else 1f

        // 1. Atmospheric backdrop unique per level
        drawBackdrop(canvas, w, h, globalAlpha)

        // 2. Signature mid-ground layer unique to each tier!
        when {
            level == 1 -> drawGoldenSunburst(canvas, w * 0.5f, h * 0.45f, min(w, h) * 0.65f, globalAlpha)
            level == 2 -> drawAuroraRibbon(canvas, w, h, globalAlpha)
            level == 3 -> drawElectricLightningArcs(canvas, w * 0.5f, h * 0.45f, min(w, h) * 0.46f, globalAlpha)
            level == 4 -> drawGalaxyRings(canvas, w * 0.5f, h * 0.45f, min(w, h) * 0.40f, globalAlpha, ringCount = 3)
            level >= 5 -> {
                drawWarpStarfield(canvas, w * 0.5f, h * 0.45f, globalAlpha)
                drawCosmicMandala(canvas, w * 0.5f, h * 0.45f, min(w, h) * 0.36f, globalAlpha)
                drawTwinHelixBeams(canvas, w, h, globalAlpha)
                drawGalaxyRings(canvas, w * 0.5f, h * 0.45f, min(w, h) * 0.43f, globalAlpha, ringCount = 3)
            }
        }

        // 3. Shockwaves
        for (s in shockwaves) {
            if (s.ageSec < 0f) continue
            val t = (s.ageSec / s.lifeSec).coerceIn(0f, 1f)
            strokePaint.strokeWidth = s.strokeWidth * (1f - t * 0.6f)
            strokePaint.color = s.color
            strokePaint.alpha = ((1f - t) * 215 * globalAlpha).toInt().coerceIn(0, 255)
            canvas.drawCircle(s.cx, s.cy, s.radius, strokePaint)
        }

        // 4. Launching rockets (Lv.2)
        for (r in rockets) {
            paint.color = Color.WHITE
            paint.alpha = (240 * globalAlpha).toInt()
            canvas.drawCircle(r.x, r.y, 3.8f * d, paint)
            strokePaint.color = r.primaryColor
            strokePaint.strokeWidth = 3f * d
            strokePaint.alpha = (180 * globalAlpha).toInt()
            canvas.drawLine(r.x, r.y, r.x - r.vx * 0.05f, r.y - r.vy * 0.05f, strokePaint)
        }

        // 5. All particles
        drawParticles(canvas, d, globalAlpha)

        // 6. Center Celebratory Banner (+ Floating Golden Crown for Lv.4+)
        drawBannerCard(canvas, w, h, d, globalAlpha)
        if (level >= 4) {
            drawFloatingCrown(canvas, w * 0.5f, h * 0.45f - 96f * d, d, globalAlpha)
        }
    }

    private fun drawBackdrop(canvas: Canvas, w: Float, h: Float, globalAlpha: Float) {
        val bgAlpha = when {
            level >= 5 -> (225 * globalAlpha).toInt()
            level == 4 -> (210 * globalAlpha).toInt()
            level == 3 -> (192 * globalAlpha).toInt()
            level == 2 -> (178 * globalAlpha).toInt()
            level == 1 -> (142 * globalAlpha).toInt()
            else -> (118 * globalAlpha).toInt()
        }.coerceIn(0, 255)

        val centerColor = when {
            level >= 5 -> Color.argb(bgAlpha, 28, 12, 74)
            level == 4 -> Color.argb(bgAlpha, 52, 16, 88)
            level == 3 -> Color.argb(bgAlpha, 64, 16, 38)
            level == 2 -> Color.argb(bgAlpha, 12, 26, 62)
            level == 1 -> Color.argb(bgAlpha, 22, 54, 40)
            else -> Color.argb(bgAlpha, 56, 26, 44)
        }
        val edgeColor = Color.argb((bgAlpha * 0.9f).toInt(), 8, 10, 20)

        paint.shader = RadialGradient(w * 0.5f, h * 0.44f, min(w, h) * 0.88f, centerColor, edgeColor, Shader.TileMode.CLAMP)
        paint.alpha = 255
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
    }

    private fun drawGoldenSunburst(canvas: Canvas, cx: Float, cy: Float, maxR: Float, globalAlpha: Float) {
        val rayCount = 12
        val baseAngle = elapsedSec * 18f
        paint.color = 0xFFFFD166.toInt()
        paint.alpha = (46 * globalAlpha).toInt().coerceIn(0, 255)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(baseAngle)
        val path = Path()
        for (i in 0 until rayCount) {
            val a1 = (i * 360.0 / rayCount) * PI / 180.0
            val a2 = ((i * 360.0 / rayCount) + 12.0) * PI / 180.0
            path.reset()
            path.moveTo(0f, 0f)
            path.lineTo((cos(a1) * maxR).toFloat(), (sin(a1) * maxR).toFloat())
            path.lineTo((cos(a2) * maxR).toFloat(), (sin(a2) * maxR).toFloat())
            path.close()
            canvas.drawPath(path, paint)
        }
        canvas.restore()
    }

    private fun drawAuroraRibbon(canvas: Canvas, w: Float, h: Float, globalAlpha: Float) {
        val d = density
        val path = Path()
        val yBase = h * 0.16f
        path.moveTo(0f, yBase)
        val steps = 20
        for (i in 0..steps) {
            val x = w * i / steps
            val wave = sin(i * 0.55f + elapsedSec * 2.2f).toFloat() * 26f * d
            path.lineTo(x, yBase + wave)
        }
        path.lineTo(w, yBase + 85f * d)
        for (i in steps downTo 0) {
            val x = w * i / steps
            val wave = cos(i * 0.45f + elapsedSec * 1.8f).toFloat() * 22f * d
            path.lineTo(x, yBase + 75f * d + wave)
        }
        path.close()
        paint.shader = LinearGradient(
            0f, yBase, w, yBase + 80f * d,
            intArrayOf(0x0000F5D4, 0x6600F5D4, 0x6638BDF8, 0x66A855F7, 0x00A855F7),
            null,
            Shader.TileMode.CLAMP
        )
        paint.alpha = (190 * globalAlpha).toInt().coerceIn(0, 255)
        canvas.drawPath(path, paint)
        paint.shader = null
    }

    private fun drawElectricLightningArcs(canvas: Canvas, cx: Float, cy: Float, radius: Float, globalAlpha: Float) {
        val d = density
        // Deterministic pseudo-flicker so bolts snap sharply ~10 times/sec
        val seed = (elapsedSec * 11f).toInt()
        val rng = Random(seed)
        val boltCount = 5
        for (b in 0 until boltCount) {
            val baseAngle = rng.nextFloat() * (2f * PI.toFloat())
            val startR = radius * 0.42f
            val endR = radius * (0.95f + rng.nextFloat() * 0.35f)
            val path = Path()
            var curX = cx + cos(baseAngle) * startR
            var curY = cy + sin(baseAngle) * startR
            path.moveTo(curX, curY)
            val segs = 6
            for (s in 1..segs) {
                val t = s.toFloat() / segs
                val r = startR + (endR - startR) * t
                val jitter = (rng.nextFloat() - 0.5f) * 24f * d
                val nx = cx + cos(baseAngle) * r - sin(baseAngle) * jitter
                val ny = cy + sin(baseAngle) * r + cos(baseAngle) * jitter
                path.lineTo(nx, ny)
                curX = nx
                curY = ny
            }
            strokePaint.color = if (b % 2 == 0) 0xFF00F5D4.toInt() else 0xFFFEE440.toInt()
            strokePaint.strokeWidth = 4.5f * d
            strokePaint.alpha = (85 * globalAlpha).toInt()
            canvas.drawPath(path, strokePaint)

            strokePaint.color = Color.WHITE
            strokePaint.strokeWidth = 1.6f * d
            strokePaint.alpha = (210 * globalAlpha).toInt()
            canvas.drawPath(path, strokePaint)
        }
    }

    private fun drawGalaxyRings(canvas: Canvas, cx: Float, cy: Float, radius: Float, globalAlpha: Float, ringCount: Int) {
        val d = density
        val ringColors = intArrayOf(0xFFFFD700.toInt(), 0xFF38BDF8.toInt(), 0xFFFF6EC7.toInt())
        for (rIdx in 0 until ringCount) {
            val tilt = (rIdx - 1) * 28f + 12f
            val rotAngle = elapsedSec * (52f + rIdx * 24f) * (if (rIdx % 2 == 0) 1f else -1f)
            val rx = radius * (0.82f + rIdx * 0.14f)
            val ry = rx * 0.34f

            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(tilt)

            strokePaint.strokeWidth = 1.8f * d
            strokePaint.color = ringColors[rIdx % ringColors.size]
            strokePaint.alpha = (110 * globalAlpha).toInt().coerceIn(0, 255)
            canvas.drawOval(RectF(-rx, -ry, rx, ry), strokePaint)

            val starDots = 14
            for (i in 0 until starDots) {
                val theta = (rotAngle * PI / 180.0) + (2.0 * PI * i / starDots)
                val sx = (cos(theta) * rx).toFloat()
                val sy = (sin(theta) * ry).toFloat()
                paint.color = if (i % 2 == 0) 0xFFFFF3B0.toInt() else ringColors[(rIdx + 1) % ringColors.size]
                paint.alpha = (230 * globalAlpha).toInt().coerceIn(0, 255)
                canvas.drawCircle(sx, sy, (2.4f + (i % 3)) * d, paint)
            }
            canvas.restore()
        }
    }

    private fun drawWarpStarfield(canvas: Canvas, cx: Float, cy: Float, globalAlpha: Float) {
        val d = density
        strokePaint.strokeCap = Paint.Cap.ROUND
        for (ws in warpStars) {
            val len = (ws.speed * 0.045f).coerceIn(6f * d, 42f * d)
            val x1 = cx + cos(ws.angle) * ws.dist
            val y1 = cy + sin(ws.angle) * ws.dist
            val x0 = cx + cos(ws.angle) * (ws.dist - len).coerceAtLeast(2f)
            val y0 = cy + sin(ws.angle) * (ws.dist - len).coerceAtLeast(2f)
            strokePaint.color = ws.color
            strokePaint.strokeWidth = 2.2f * d
            strokePaint.alpha = (195 * globalAlpha).toInt().coerceIn(0, 255)
            canvas.drawLine(x0, y0, x1, y1, strokePaint)
        }
    }

    private fun drawCosmicMandala(canvas: Canvas, cx: Float, cy: Float, radius: Float, globalAlpha: Float) {
        val d = density
        val pulse = 0.92f + 0.08f * sin(elapsedSec * 4.5f).toFloat()
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(elapsedSec * 22f)
        strokePaint.strokeWidth = 1.6f * d
        val petals = 12
        for (i in 0 until petals) {
            canvas.save()
            canvas.rotate(i * (360f / petals))
            strokePaint.color = if (i % 2 == 0) 0xFFFFD700.toInt() else 0xFF00F5D4.toInt()
            strokePaint.alpha = (95 * globalAlpha).toInt().coerceIn(0, 255)
            val r = radius * pulse
            canvas.drawOval(RectF(-r * 0.22f, -r, r * 0.22f, 0f), strokePaint)
            canvas.restore()
        }
        canvas.restore()
    }

    private fun drawTwinHelixBeams(canvas: Canvas, w: Float, h: Float, globalAlpha: Float) {
        val d = density
        val p1 = Path()
        val p2 = Path()
        val steps = 36
        for (i in 0..steps) {
            val y = h * i / steps
            val phase = i * 0.35f - elapsedSec * 4.2f
            val amp = w * 0.28f
            val x1 = w * 0.5f + sin(phase).toFloat() * amp
            val x2 = w * 0.5f - sin(phase).toFloat() * amp
            if (i == 0) {
                p1.moveTo(x1, y)
                p2.moveTo(x2, y)
            } else {
                p1.lineTo(x1, y)
                p2.lineTo(x2, y)
            }
        }
        strokePaint.strokeWidth = 3f * d
        strokePaint.color = 0xFF00F5D4.toInt()
        strokePaint.alpha = (85 * globalAlpha).toInt()
        canvas.drawPath(p1, strokePaint)
        strokePaint.color = 0xFFFF6EC7.toInt()
        strokePaint.alpha = (85 * globalAlpha).toInt()
        canvas.drawPath(p2, strokePaint)
    }

    private fun drawFloatingCrown(canvas: Canvas, cx: Float, cy: Float, d: Float, globalAlpha: Float) {
        val bob = sin(elapsedSec * 4f).toFloat() * 5f * d
        val y = cy + bob
        canvas.save()
        canvas.translate(cx, y)

        // Golden halo behind crown
        paint.color = 0xFFFFD700.toInt()
        paint.alpha = (75 * globalAlpha).toInt()
        canvas.drawCircle(0f, 0f, 34f * d, paint)

        val crown = Path().apply {
            moveTo(-24f * d, 14f * d)
            lineTo(-28f * d, -10f * d)
            lineTo(-12f * d, 2f * d)
            lineTo(0f, -18f * d)
            lineTo(12f * d, 2f * d)
            lineTo(28f * d, -10f * d)
            lineTo(24f * d, 14f * d)
            close()
        }
        paint.color = 0xFFFFD700.toInt()
        paint.alpha = (250 * globalAlpha).toInt()
        canvas.drawPath(crown, paint)

        strokePaint.color = 0xFFFFF8DC.toInt()
        strokePaint.strokeWidth = 2f * d
        strokePaint.alpha = (230 * globalAlpha).toInt()
        canvas.drawPath(crown, strokePaint)

        // Three tiny glowing jewels on crown tips
        val jewelColors = intArrayOf(0xFFFF4D6D.toInt(), 0xFF38BDF8.toInt(), 0xFF34D399.toInt())
        val pts = arrayOf(Pair(-28f * d, -10f * d), Pair(0f, -18f * d), Pair(28f * d, -10f * d))
        pts.forEachIndexed { i, (px, py) ->
            paint.color = jewelColors[i]
            paint.alpha = (255 * globalAlpha).toInt()
            canvas.drawCircle(px, py, 3.6f * d, paint)
        }
        canvas.restore()
    }

    private fun drawParticles(canvas: Canvas, d: Float, globalAlpha: Float) {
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
                    val flip = cos(elapsedSec * 7f + p.rotation).toFloat().coerceIn(-1f, 1f)
                    canvas.drawRect(-p.size * 0.55f, -p.size * 0.30f * flip, p.size * 0.55f, p.size * 0.30f * flip, paint)
                    canvas.restore()
                }
                ParticleKind.BALLOON -> {
                    // Cute floating balloon with wavy string & highlight
                    paint.alpha = (a * 0.82f).toInt()
                    val rx = p.size * 0.72f
                    val ry = p.size * 0.90f
                    canvas.drawOval(RectF(p.x - rx, p.y - ry, p.x + rx, p.y + ry), paint)
                    paint.color = Color.WHITE
                    paint.alpha = (a * 0.55f).toInt()
                    canvas.drawCircle(p.x - rx * 0.35f, p.y - ry * 0.35f, p.size * 0.16f, paint)
                    strokePaint.color = 0xFFE2E8F0.toInt()
                    strokePaint.strokeWidth = 1.2f * d
                    strokePaint.alpha = (a * 0.65f).toInt()
                    val sway = sin(elapsedSec * 5f + p.phase).toFloat() * 5f * d
                    canvas.drawLine(p.x, p.y + ry, p.x + sway, p.y + ry + 22f * d, strokePaint)
                }
                ParticleKind.CANDY -> {
                    canvas.save()
                    canvas.translate(p.x, p.y)
                    canvas.rotate(p.rotation)
                    // Wrapped candy wings + round center
                    val r = p.size * 0.65f
                    val wing = Path().apply {
                        moveTo(-r * 1.7f, -r * 0.6f)
                        lineTo(-r * 0.8f, 0f)
                        lineTo(-r * 1.7f, r * 0.6f)
                        close()
                        moveTo(r * 1.7f, -r * 0.6f)
                        lineTo(r * 0.8f, 0f)
                        lineTo(r * 1.7f, r * 0.6f)
                        close()
                    }
                    canvas.drawPath(wing, paint)
                    canvas.drawCircle(0f, 0f, r, paint)
                    paint.color = Color.WHITE
                    paint.alpha = (a * 0.85f).toInt()
                    canvas.drawRect(-r * 0.25f, -r * 0.7f, r * 0.25f, r * 0.7f, paint)
                    canvas.restore()
                }
                ParticleKind.COIN -> {
                    canvas.save()
                    canvas.translate(p.x, p.y)
                    val spin = (0.25f + 0.75f * kotlin.math.abs(cos(elapsedSec * 8f + p.rotation * 0.05f))).toFloat()
                    val rx = p.size * spin
                    val ry = p.size
                    paint.color = p.secondaryColor
                    paint.alpha = a
                    canvas.drawOval(RectF(-rx, -ry, rx, ry), paint)
                    paint.color = p.color
                    canvas.drawOval(RectF(-rx * 0.82f, -ry * 0.82f, rx * 0.82f, ry * 0.82f), paint)
                    canvas.restore()
                }
                ParticleKind.STEAM -> {
                    paint.alpha = (a * 0.22f).toInt()
                    canvas.drawCircle(p.x, p.y, p.size * (0.7f + p.ageSec * 0.35f), paint)
                }
                ParticleKind.HEART -> drawHeart(canvas, p.x, p.y, p.size)
                ParticleKind.SPARK, ParticleKind.WILLOW -> {
                    canvas.drawCircle(p.x, p.y, p.size * 0.5f, paint)
                    strokePaint.color = p.color
                    strokePaint.strokeWidth = p.size * 0.48f
                    strokePaint.alpha = (a * (if (p.kind == ParticleKind.WILLOW) 0.68f else 0.45f)).toInt()
                    val tailFactor = if (p.kind == ParticleKind.WILLOW) 0.085f else 0.04f
                    canvas.drawLine(p.x, p.y, p.x - p.vx * tailFactor, p.y - p.vy * tailFactor, strokePaint)
                }
                ParticleKind.EMBER -> {
                    val glow = (0.6f + 0.4f * sin(elapsedSec * 14f + p.phase)).toFloat()
                    paint.alpha = (a * glow).toInt().coerceIn(0, 255)
                    canvas.drawCircle(p.x, p.y, p.size * 0.6f, paint)
                    paint.color = Color.WHITE
                    paint.alpha = (a * glow * 0.7f).toInt().coerceIn(0, 255)
                    canvas.drawCircle(p.x, p.y, p.size * 0.25f, paint)
                }
                ParticleKind.STAR, ParticleKind.STARDUST -> {
                    val twinkle = (0.55f + 0.45f * sin(elapsedSec * 12f + p.rotation)).toFloat()
                    paint.alpha = (a * twinkle).toInt().coerceIn(0, 255)
                    drawFourPointStar(canvas, p.x, p.y, p.size * 0.9f, p.rotation)
                }
                ParticleKind.METEOR -> {
                    strokePaint.color = p.color
                    strokePaint.strokeWidth = p.size * 0.72f
                    strokePaint.strokeCap = Paint.Cap.ROUND
                    strokePaint.alpha = (a * 0.48f).toInt()
                    canvas.drawLine(p.x, p.y, p.x - p.vx * 0.16f, p.y - p.vy * 0.16f, strokePaint)
                    paint.alpha = a
                    canvas.drawCircle(p.x, p.y, p.size * 0.7f, paint)
                    paint.color = Color.WHITE
                    paint.alpha = a
                    canvas.drawCircle(p.x, p.y, p.size * 0.35f, paint)
                }
            }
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
        val popT = (elapsedSec / 0.35f).coerceIn(0f, 1f)
        val scale = if (popT < 1f) {
            val overshoot = 1f + 0.14f * sin(popT * PI).toFloat()
            (0.6f + 0.4f * popT) * overshoot
        } else {
            1f
        }

        val cardW = min(w * 0.84f, 344f * d)
        val cardH = 152f * d
        val cx = w * 0.5f
        val cy = h * 0.45f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(scale, scale)

        val rect = RectF(-cardW / 2f, -cardH / 2f, cardW / 2f, cardH / 2f)
        cardPaint.color = when {
            level >= 5 -> Color.argb((238 * globalAlpha).toInt(), 20, 12, 54)
            level == 4 -> Color.argb((235 * globalAlpha).toInt(), 36, 16, 68)
            level == 3 -> Color.argb((235 * globalAlpha).toInt(), 42, 16, 36)
            level == 2 -> Color.argb((235 * globalAlpha).toInt(), 14, 28, 58)
            level == 1 -> Color.argb((235 * globalAlpha).toInt(), 14, 46, 34)
            else -> Color.argb((235 * globalAlpha).toInt(), 44, 24, 38)
        }
        canvas.drawRoundRect(rect, 22f * d, 22f * d, cardPaint)

        cardBorderPaint.strokeWidth = (if (level >= 4) 3f else 2.2f) * d
        cardBorderPaint.color = when {
            level >= 5 -> 0xFF00F5D4.toInt()
            level == 4 -> 0xFFFFD700.toInt()
            level == 3 -> 0xFFFF4D6D.toInt()
            level == 2 -> 0xFF38BDF8.toInt()
            level == 1 -> 0xFFFFD166.toInt()
            else -> 0xFFFF8FA3.toInt()
        }
        cardBorderPaint.alpha = (235 * globalAlpha).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(rect, 22f * d, 22f * d, cardBorderPaint)

        textPaint.textSize = 20f * d
        textPaint.color = if (level >= 1) 0xFFFFE066.toInt() else 0xFFFFFFFF.toInt()
        textPaint.alpha = (255 * globalAlpha).toInt().coerceIn(0, 255)
        canvas.drawText(bannerTitle, 0f, -18f * d, textPaint)

        subTextPaint.textSize = 13.5f * d
        subTextPaint.color = 0xFFE2E8F0.toInt()
        subTextPaint.alpha = (235 * globalAlpha).toInt().coerceIn(0, 255)
        val lines = bannerSubtitle.split("\n")
        lines.forEachIndexed { idx, line ->
            canvas.drawText(line, 0f, (12f + idx * 19f) * d, subTextPaint)
        }

        if (elapsedSec >= 1.0f) {
            hintTextPaint.textSize = 11.5f * d
            hintTextPaint.color = 0xFF94A3B8.toInt()
            hintTextPaint.alpha = (195 * globalAlpha).toInt().coerceIn(0, 255)
            canvas.drawText(tapHintText, 0f, cardH / 2f - 14f * d, hintTextPaint)
        }

        canvas.restore()
    }
}
