package com.lyricssync.app.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.provider.Settings
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A Views-only liquid favorite button.
 *
 * The heart is one reusable [Path]. The two liquid waves are clipped to that
 * path, while the droplets are drawn after the clip has been restored. A single
 * reusable [ValueAnimator] owns the complete like/unlike timeline; reversing a
 * tap starts from the currently painted liquid level instead of from empty.
 */
class LiquidHeartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** Called on tap; return the persisted favorite value, or null if unavailable. */
    var onFavoriteToggle: (() -> Boolean?)? = null

    val isFavorite: Boolean get() = targetFavorite
    val isAnimating: Boolean get() = transitioning || animator.isStarted

    private enum class Transition { IDLE, FILL, DRAIN }

    private var targetFavorite = false
    private var transitioning = false
    private var transition = Transition.IDLE

    // Current painted values. These are deliberately fields, not objects created
    // while drawing, so a frame only mutates cached Canvas/Paint/Path instances.
    private var liquid = 0f
    private var likeTime = 0f
    private var outlineAlpha = 1f
    private var heartScale = 1f
    private var waveTime = 0f
    private var waveStrength = 0f
    private var dropsEnabled = false

    private var transitionStartLiquid = 0f
    private var transitionStartLikeTime = 0f
    private var transitionStartWaveTime = 0f
    private var transitionStartWaveStrength = 0f
    private var transitionStartOutline = 1f
    private var transitionStartScale = 1f

    private var hapticOnFull = false
    private var fullHapticSent = false
    private var animatorCancelled = false

    private val density: Float get() = resources.displayMetrics.density
    private fun dp(value: Float): Float = value * density

    private val heartFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val frontWavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val backWavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        alpha = 205
    }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val heartPath = Path()
    private val frontWavePath = Path()
    private val backWavePath = Path()
    private val heartBounds = RectF()

    private var frontShader: LinearGradient? = null
    private var backShader: LinearGradient? = null
    private var outlineColor = Color.WHITE

    // Seven droplets, with different origins, directions, sizes and delays.
    // These arrays are allocated once with the View, never in onDraw().
    private val dropOriginX = floatArrayOf(.25f, .36f, .50f, .64f, .75f, .30f, .70f)
    private val dropOriginY = floatArrayOf(.24f, .14f, .20f, .14f, .24f, .17f, .17f)
    private val dropDirectionX = floatArrayOf(-1f, -.65f, -.20f, .20f, 1f, -.85f, .85f)
    private val dropDirectionY = floatArrayOf(-.20f, -.75f, -1f, -1f, -.20f, .10f, .10f)
    private val dropRadiusDp = floatArrayOf(2.8f, 2.0f, 3.2f, 2.4f, 3.0f, 1.8f, 2.2f)

    private val animator = ValueAnimator.ofFloat(0f, 1f)

    init {
        isClickable = true
        isFocusable = true
        minimumWidth = dp(48f).toInt()
        minimumHeight = dp(48f).toInt()
        contentDescription = ADD_LABEL
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener { renderTransition(it.animatedValue as Float) }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
                animatorCancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (animatorCancelled) return
                finishTransition()
            }
        })
    }

    /** Binds storage/track/theme state without starting an arrival animation. */
    fun setFavorite(value: Boolean, animate: Boolean = false) {
        setFavoriteInternal(value, animate, fromUser = false)
    }

    fun setOutlineColor(color: Int) {
        if (outlineColor == color) return
        outlineColor = color
        invalidate()
    }

    /** Stops motion and leaves the last persisted state visible. */
    fun stopAnimation() {
        cancelAnimator()
        applyRestingState(targetFavorite)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = dp(48f).toInt()
        setMeasuredDimension(
            resolveSize(max(desired, suggestedMinimumWidth), widthMeasureSpec),
            resolveSize(max(desired, suggestedMinimumHeight), heightMeasureSpec)
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGeometry()
    }

    private fun rebuildGeometry() {
        val horizontalPadding = dp(3f)
        val verticalPadding = dp(3f)
        val availableWidth = (width - paddingLeft - paddingRight - horizontalPadding * 2f)
            .coerceAtLeast(0f)
        val availableHeight = (height - paddingTop - paddingBottom - verticalPadding * 2f)
            .coerceAtLeast(0f)
        val size = min(availableWidth, availableHeight)
        if (size <= 0f) {
            heartBounds.set(0f, 0f, 0f, 0f)
            heartPath.reset()
            return
        }

        val centerX = (paddingLeft + width - paddingRight) / 2f
        val centerY = (paddingTop + height - paddingBottom) / 2f
        heartBounds.set(
            centerX - size / 2f,
            centerY - size / 2f,
            centerX + size / 2f,
            centerY + size / 2f
        )
        buildHeartPath()

        // Shaders are rebuilt only on layout/configuration changes, never per frame.
        frontShader = LinearGradient(
            0f, heartBounds.top, 0f, heartBounds.bottom,
            intArrayOf(0xFFF21850.toInt(), CRIMSON, 0xFFB90532.toInt()),
            null, Shader.TileMode.CLAMP
        )
        backShader = LinearGradient(
            0f, heartBounds.top, 0f, heartBounds.bottom,
            intArrayOf(0xFFFFC0D0.toInt(), PINK, 0xFFF65C8C.toInt()),
            null, Shader.TileMode.CLAMP
        )
        heartFillPaint.shader = null
        heartFillPaint.color = CRIMSON
        frontWavePaint.shader = frontShader
        backWavePaint.shader = backShader
        outlinePaint.strokeWidth = dp(1.8f)
    }

    private fun buildHeartPath() {
        val left = heartBounds.left
        val top = heartBounds.top
        val right = heartBounds.right
        val bottom = heartBounds.bottom
        val width = heartBounds.width()
        val height = heartBounds.height()
        val centerX = heartBounds.centerX()

        heartPath.reset()
        heartPath.moveTo(centerX, bottom)
        heartPath.cubicTo(
            left - width * .10f, bottom - height * .25f,
            left, top + height * .43f,
            left + width * .23f, top + height * .18f
        )
        heartPath.cubicTo(
            left + width * .40f, top - height * .03f,
            centerX - width * .10f, top + height * .02f,
            centerX, top + height * .22f
        )
        heartPath.cubicTo(
            centerX + width * .10f, top + height * .02f,
            right - width * .40f, top - height * .03f,
            right - width * .23f, top + height * .18f
        )
        heartPath.cubicTo(
            right, top + height * .43f,
            right + width * .10f, bottom - height * .25f,
            centerX, bottom
        )
        heartPath.close()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (heartBounds.width() <= 0f || heartBounds.height() <= 0f) return

        val scale = heartScale.coerceIn(.75f, 1.20f)
        canvas.save()
        canvas.scale(scale, scale, heartBounds.centerX(), heartBounds.centerY())
        drawHeart(canvas)
        // This is outside the heart clip: droplets can fan beyond the curves.
        drawDrops(canvas)
        canvas.restore()
    }

    private fun drawHeart(canvas: Canvas) {
        if (liquid <= .001f) {
            drawOutline(canvas)
            return
        }

        // At rest the full heart is a single solid crimson path, with no outline.
        if (liquid >= .999f && outlineAlpha <= .001f) {
            heartFillPaint.shader = null
            heartFillPaint.color = CRIMSON
            canvas.drawPath(heartPath, heartFillPaint)
            return
        }

        val surface = heartBounds.bottom - liquid * heartBounds.height()
        val amplitude = heartBounds.height() * .055f * waveStrength

        canvas.save()
        canvas.clipPath(heartPath)
        if (transition == Transition.FILL && amplitude > .05f) {
            buildWave(
                backWavePath,
                surface - amplitude * .65f,
                amplitude * .85f,
                -waveTime * .013f + 1.7f,
                -1f
            )
            canvas.drawPath(backWavePath, backWavePaint)
        }
        buildWave(
            frontWavePath,
            surface + amplitude * .15f,
            amplitude,
            waveTime * .018f,
            1f
        )
        canvas.drawPath(frontWavePath, frontWavePaint)
        canvas.restore()
        drawOutline(canvas)
    }

    /** Builds a reusable wave path; all coordinates remain inside cached objects. */
    private fun buildWave(
        path: Path,
        surface: Float,
        amplitude: Float,
        phase: Float,
        direction: Float
    ) {
        val left = heartBounds.left - dp(2f)
        val right = heartBounds.right + dp(2f)
        val bottom = heartBounds.bottom + dp(2f)
        path.reset()
        path.moveTo(left, surface + sin(phase) * amplitude)
        var step = 1
        while (step <= 12) {
            val x = left + (right - left) * step / 12f
            val y = surface + sin(phase + step * .55f * direction) * amplitude
            path.lineTo(x, y)
            step++
        }
        path.lineTo(right, bottom)
        path.lineTo(left, bottom)
        path.close()
    }

    private fun drawOutline(canvas: Canvas) {
        if (outlineAlpha <= .001f) return
        outlinePaint.color = outlineColor.withAlpha(outlineAlpha)
        canvas.drawPath(heartPath, outlinePaint)
    }

    private fun drawDrops(canvas: Canvas) {
        if (!dropsEnabled) return
        var index = 0
        while (index < LiquidHeartMath.DROP_COUNT) {
            if (LiquidHeartMath.dropActive(likeTime, index)) {
                val progress = LiquidHeartMath.dropProgress(likeTime, index)
                val eased = 1f - (1f - progress) * (1f - progress)
                val originX = heartBounds.left + heartBounds.width() * dropOriginX[index]
                val originY = heartBounds.top + heartBounds.height() * dropOriginY[index]
                val travel = dp(6f + (index % 3).toFloat() * 1.5f)
                val x = originX + dropDirectionX[index] * travel * eased
                val y = originY + dropDirectionY[index] * travel * eased +
                    heartBounds.height() * .16f * progress * progress
                val radius = dp(dropRadiusDp[index]) * (1f - progress)
                if (radius > .05f) {
                    dropPaint.color = (if (index % 2 == 0) CRIMSON else PINK)
                        .withAlpha(1f - progress)
                    canvas.drawCircle(x, y, radius, dropPaint)
                }
            }
            index++
        }
    }

    private fun setFavoriteInternal(value: Boolean, animate: Boolean, fromUser: Boolean) {
        val wasFull = liquid >= .999f
        targetFavorite = value
        updateContentDescription()

        if (!animate || !animationsEnabled()) {
            cancelAnimator()
            applyRestingState(value)
            invalidate()
            if (fromUser && value && !wasFull) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            return
        }
        startTransition(value, fromUser)
    }

    private fun startTransition(value: Boolean, fromUser: Boolean) {
        val previousTransition = transition
        val startLiquid = liquid
        if ((value && startLiquid >= .999f &&
                likeTime >= LiquidHeartMath.LIKE_DURATION_MS.toFloat()) ||
            (!value && startLiquid <= .001f)
        ) {
            cancelAnimator()
            applyRestingState(value)
            invalidate()
            return
        }

        cancelAnimator()
        val startLike = if (value && previousTransition == Transition.FILL) {
            likeTime
        } else {
            startLiquid * LiquidHeartMath.FILL_RISE_MS
        }
        val duration = if (value) {
            LiquidHeartMath.fillingDuration(startLike)
        } else {
            LiquidHeartMath.UNLIKE_DURATION_MS
        }

        transitionStartLiquid = startLiquid
        transitionStartLikeTime = startLike.coerceIn(
            0f, LiquidHeartMath.LIKE_DURATION_MS.toFloat()
        )
        transitionStartWaveTime = waveTime
        transitionStartWaveStrength = waveStrength
        transitionStartOutline = outlineAlpha
        transitionStartScale = heartScale
        transition = if (value) Transition.FILL else Transition.DRAIN
        dropsEnabled = value
        hapticOnFull = fromUser
        fullHapticSent = startLike >= LiquidHeartMath.OUTLINE_FADE_END_MS
        transitioning = true
        animatorCancelled = false
        animator.duration = duration
        animator.start()
        invalidate()
    }

    private fun renderTransition(fraction: Float) {
        val t = fraction.coerceIn(0f, 1f)
        when (transition) {
            Transition.FILL -> {
                val time = lerp(
                    transitionStartLikeTime,
                    LiquidHeartMath.LIKE_DURATION_MS.toFloat(),
                    t
                )
                likeTime = time
                liquid = LiquidHeartMath.liquidAt(time)
                val targetOutline = LiquidHeartMath.outlineAt(time)
                val targetScale = LiquidHeartMath.scaleAt(time)
                val targetWave = LiquidHeartMath.waveStrengthAt(time)
                if (transitionStartLikeTime <= 0f && transitionStartLiquid <= 0f) {
                    // The normal empty-to-full timeline uses the exact keyframes.
                    outlineAlpha = targetOutline
                    heartScale = targetScale
                    waveStrength = targetWave
                } else {
                    // A reversed gesture keeps its current outline/scale and eases
                    // into the remaining timeline without a visual jump.
                    val blend = LiquidHeartMath.smooth(t)
                    outlineAlpha = lerp(transitionStartOutline, targetOutline, blend)
                    heartScale = lerp(transitionStartScale, targetScale, blend)
                    waveStrength = lerp(transitionStartWaveStrength, targetWave, blend)
                }
                waveTime = transitionStartWaveTime + (time - transitionStartLikeTime)
                if (hapticOnFull && !fullHapticSent &&
                    time >= LiquidHeartMath.OUTLINE_FADE_END_MS
                ) {
                    fullHapticSent = true
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }

            Transition.DRAIN -> {
                val eased = LiquidHeartMath.smooth(t)
                liquid = transitionStartLiquid * (1f - eased)
                likeTime = liquid * LiquidHeartMath.FILL_RISE_MS
                outlineAlpha = lerp(transitionStartOutline, 1f, eased)
                heartScale = lerp(transitionStartScale, 1f, eased)
                waveTime = transitionStartWaveTime + LiquidHeartMath.UNLIKE_DURATION_MS.toFloat() * t
                // One gentle wave; droplets stay disabled during every drain.
                waveStrength = sin(PI.toFloat() * t) * .45f
            }

            Transition.IDLE -> Unit
        }
        invalidate()
    }

    private fun finishTransition() {
        applyRestingState(targetFavorite)
        invalidate()
    }

    private fun applyRestingState(value: Boolean) {
        transition = Transition.IDLE
        transitioning = false
        dropsEnabled = false
        liquid = if (value) 1f else 0f
        likeTime = if (value) LiquidHeartMath.LIKE_DURATION_MS.toFloat() else 0f
        outlineAlpha = if (value) 0f else 1f
        heartScale = 1f
        waveTime = 0f
        waveStrength = 0f
        hapticOnFull = false
        fullHapticSent = value
    }

    private fun cancelAnimator() {
        transitioning = false
        if (!animator.isStarted) {
            animatorCancelled = false
            return
        }
        animatorCancelled = true
        animator.cancel()
        animatorCancelled = false
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (!isEnabled) return false
        val callback = onFavoriteToggle ?: return true
        val previous = targetFavorite
        targetFavorite = !previous
        updateContentDescription()
        transitioning = true
        val saved = try {
            callback()
        } finally {
            transitioning = false
        }
        if (saved == null) {
            setFavorite(previous, animate = false)
            return true
        }
        // One light tap haptic; the full haptic is emitted by the fill timeline.
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        setFavoriteInternal(saved, animate = true, fromUser = true)
        return true
    }

    private fun updateContentDescription() {
        contentDescription = if (targetFavorite) REMOVE_LABEL else ADD_LABEL
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.CheckBox"
        info.isCheckable = true
        info.isChecked = targetFavorite
        info.contentDescription = contentDescription
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) stopAnimation()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    private fun animationsEnabled(): Boolean =
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f

    private fun lerp(from: Float, to: Float, fraction: Float): Float =
        from + (to - from) * fraction

    private fun Int.withAlpha(multiplier: Float): Int {
        val alpha = ((this ushr 24) and 0xFF) * multiplier.coerceIn(0f, 1f)
        return (this and 0x00FFFFFF) or ((alpha.toInt() and 0xFF) shl 24)
    }

    private companion object {
        const val ADD_LABEL = "Add to favorites"
        const val REMOVE_LABEL = "Remove from favorites"
        val CRIMSON = 0xFFE4083F.toInt()
        val PINK = 0xFFFF8FB1.toInt()
    }
}
