package com.lyricssync.app.ui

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
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * A Views-only, Canvas-drawn paw pull-to-refresh indicator.
 *
 * The view owns one reusable animator. Pull distance is applied directly while
 * the finger is down; release, dangling, gripping, yanking and cancellation are
 * all evaluated from that animator's clock. This keeps the list and the paw on
 * exactly the same motion timeline and avoids allocating drawing objects in
 * [onDraw].
 */
class PawPullRefreshIndicator @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private enum class Phase { IDLE, PULL, RELEASE, WAIT, GRIP, YANK, CANCEL }

    private val density: Float get() = resources.displayMetrics.density

    // All drawing objects are reused. In particular, onDraw below only mutates
    // the canvas and draws these objects; it never creates a Path or RectF.
    private val pawPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val toeHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowShapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val foldDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val foldLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val spinnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val pawPath = Path()
    private val highlightPath = Path()
    private val toeRects = Array(TOE_COUNT) { RectF() }
    private val toeHighlightRects = Array(TOE_COUNT) { RectF() }
    private val foldPaths = Array(FOLD_COUNT) { Path() }
    private val shadowRect = RectF()
    private val spinnerBounds = RectF()
    private val screenLocation = IntArray(2)

    private var pawShader: LinearGradient? = null
    private var shadowShader: RadialGradient? = null

    private var pawWidthPx = 0f
    private var pawHeightPx = 0f
    private var centerXPx = 0f
    private var safeTopPx = 0
    private var desiredTopInsetPx = 0

    private var pawTopColor = 0xFFF6A6B9.toInt()
    private var pawBottomColor = 0xFFD97598.toInt()
    private var pawOutlineColor = 0xFFB95D7C.toInt()
    private var foldLightColor = 0x66FFFFFF.toInt()
    private var foldDarkColor = 0x55000000.toInt()
    private var spinnerColor = 0xFFF3A2B8.toInt()

    private var phase = Phase.IDLE
    private var simpleMode = false
    private var refreshing = false
    private var finishRequested = false
    private var pullPx = 0f
    private var listOffsetPx = 0f
    private var pawTopPx = 0f
    private var pawRotation = 0f
    private var toeRelaxation = 0f
    private var gripAmount = 0f
    private var foldAmount = 0f
    private var spinnerRotation = 0f

    private var launchAtMs = 0L
    private var releaseAtMs = 0L
    private var releaseStartOffset = 0f
    private var releaseStartRotation = 0f
    private var gripAtMs = 0L
    private var gripStartRotation = 0f
    private var yankAtMs = 0L
    private var yankStartPawTop = 0f
    private var cancelAtMs = 0L
    private var cancelStartOffset = 0f
    private var cancelStartRotation = 0f
    private var gripHapticSent = false

    private var timelineAnimator: ValueAnimator? = null
    private var offsetListener: ((Float) -> Unit)? = null
    private var gripListener: (() -> Unit)? = null

    init {
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        alpha = 0f
        outlinePaint.strokeWidth = dp(1.2f)
        highlightPaint.strokeWidth = dp(2.2f)
        foldDarkPaint.strokeWidth = dp(3.2f)
        foldLightPaint.strokeWidth = dp(1.1f)
        spinnerPaint.strokeWidth = dp(2.6f)
        timelineAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FRAME_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { renderTimeline(SystemClock.uptimeMillis()) }
        }
        refreshTheme()
        updateGeometry()
    }

    /** True from the first pull until the complete exit/cancel timeline is idle. */
    val isBusy: Boolean get() = phase != Phase.IDLE

    /** True for the short portions where a new gesture should be consumed. */
    val isTransitioning: Boolean
        get() = phase == Phase.RELEASE || phase == Phase.GRIP ||
            phase == Phase.YANK || phase == Phase.CANCEL

    val isRefreshing: Boolean get() = refreshing

    fun setOnOffsetChange(listener: ((Float) -> Unit)?) {
        offsetListener = listener
        listener?.invoke(listOffsetPx)
    }

    fun setOnGrip(listener: (() -> Unit)?) {
        gripListener = listener
    }

    /** Applies the resisted finger distance without starting an animator. */
    fun setPull(distance: Float) {
        if (phase != Phase.IDLE && phase != Phase.PULL) return
        val next = distance.coerceAtLeast(0f)
        if (next <= dp(1f)) {
            resetState()
            return
        }
        if (phase == Phase.IDLE) {
            simpleMode = !animationsEnabled()
            phase = Phase.PULL
            refreshing = false
            finishRequested = false
            gripHapticSent = false
        }
        pullPx = next
        listOffsetPx = next
        pawTopPx = basePawTop(next)
        pawRotation = 0f
        toeRelaxation = (next / dp(80f)).coerceIn(0f, 1f) * 0.35f
        gripAmount = 0f
        foldAmount = 0f
        spinnerRotation = 0f
        alpha = if (simpleMode) 1f else (next / dp(8f)).coerceIn(0.15f, 1f)
        updateDrawing()
        dispatchOffset()
        invalidate()
    }

    /** Starts the release/dangle timeline after the existing threshold is crossed. */
    fun launch(): Boolean {
        if (phase != Phase.PULL || pullPx <= 0f) return false
        if (!animationsEnabled()) simpleMode = true
        val now = SystemClock.uptimeMillis()
        refreshing = true
        finishRequested = false
        gripHapticSent = false
        launchAtMs = now
        releaseAtMs = now
        releaseStartOffset = listOffsetPx
        releaseStartRotation = pawRotation
        if (simpleMode) {
            phase = Phase.WAIT
            listOffsetPx = restPx()
            pawTopPx = basePawTop(restPx())
            spinnerRotation = 0f
            alpha = 1f
        } else {
            phase = Phase.RELEASE
            alpha = 1f
        }
        startTimeline()
        return true
    }

    /** Marks the scan complete; gripping still respects the 900 ms minimum. */
    fun finish() {
        if (!refreshing || phase == Phase.IDLE || phase == Phase.PULL) return
        finishRequested = true
        if (timelineAnimator?.isRunning != true) startTimeline()
    }

    /** Slips back up when a pull is cancelled or released below the threshold. */
    fun cancelPull() {
        if (phase != Phase.PULL) return
        if (simpleMode || !animationsEnabled()) {
            resetState()
            return
        }
        val now = SystemClock.uptimeMillis()
        phase = Phase.CANCEL
        cancelAtMs = now
        cancelStartOffset = listOffsetPx
        cancelStartRotation = pawRotation
        refreshing = false
        finishRequested = false
        startTimeline()
    }

    /** Stops every callback and animator when a tab/window is hidden or destroyed. */
    fun stop() = resetState()

    fun dispose() = stop()

    /**
     * Returns the remaining time until the paw has finished exiting. The activity
     * uses this instead of a fixed delay when it rebuilds a refreshed tab.
     */
    fun refreshExitRemainingMs(): Long? {
        if (!refreshing || !finishRequested || phase == Phase.IDLE || phase == Phase.PULL) {
            return null
        }
        val now = SystemClock.uptimeMillis()
        val margin = 80L
        if (simpleMode) {
            return (PawPullMath.MIN_VISIBLE_MS - (now - launchAtMs)).coerceAtLeast(0L) + margin
        }
        return when (phase) {
            Phase.RELEASE, Phase.WAIT -> {
                val releaseEnd = if (phase == Phase.RELEASE) {
                    releaseAtMs + PawPullMath.RELEASE_MS
                } else {
                    now
                }
                val earliestGrip = maxOf(launchAtMs + PawPullMath.MIN_VISIBLE_MS, releaseEnd)
                (earliestGrip - now).coerceAtLeast(0L) +
                    PawPullMath.GRIP_MS + PawPullMath.YANK_MS + margin
            }
            Phase.GRIP -> {
                (PawPullMath.GRIP_MS - (now - gripAtMs)).coerceAtLeast(0L) +
                    PawPullMath.YANK_MS + margin
            }
            Phase.YANK -> (PawPullMath.YANK_MS - (now - yankAtMs)).coerceAtLeast(0L) + margin
            else -> null
        }
    }

    fun refreshTheme() {
        val colors = Theme.colors(context)
        pawTopColor = if (colors.isLight) 0xFFE58CA4.toInt() else 0xFFF6A6B9.toInt()
        pawBottomColor = if (colors.isLight) 0xFFC96084.toInt() else 0xFFD97598.toInt()
        pawOutlineColor = if (colors.isLight) 0xFF9E4968.toInt() else 0xFFB95D7C.toInt()
        foldLightColor = if (colors.isLight) 0xAFFFFFFF.toInt() else 0x59FFFFFF.toInt()
        foldDarkColor = if (colors.isLight) 0x353A2832.toInt() else 0x66000000.toInt()
        spinnerColor = if (colors.isLight) 0xFFC65D7E.toInt() else 0xFFF3A2B8.toInt()

        outlinePaint.color = pawOutlineColor
        highlightPaint.color = if (colors.isLight) 0x80FFFFFF.toInt() else 0x66FFFFFF.toInt()
        toeHighlightPaint.color = if (colors.isLight) 0x70FFFFFF.toInt() else 0x55FFFFFF.toInt()
        shadowShapePaint.color = if (colors.isLight) 0x24493140.toInt() else 0x38000000.toInt()
        shadowPaint.color = Color.WHITE
        foldDarkPaint.color = foldDarkColor
        foldLightPaint.color = foldLightColor
        spinnerPaint.color = spinnerColor
        updateGeometry()
        invalidate()
    }

    private fun startTimeline() {
        val animator = timelineAnimator ?: return
        if (!animator.isRunning) animator.start()
        renderTimeline(SystemClock.uptimeMillis())
    }

    /** One clock drives every visual property and the list's translation. */
    private fun renderTimeline(now: Long) {
        if (phase == Phase.IDLE || phase == Phase.PULL) return
        if (simpleMode) {
            renderSimple(now)
            return
        }
        when (phase) {
            Phase.RELEASE -> {
                val elapsed = now - releaseAtMs
                val t = PawPullMath.clamp01(elapsed / PawPullMath.RELEASE_MS.toFloat())
                listOffsetPx = PawPullMath.releaseOffset(releaseStartOffset, restPx(), elapsed)
                pawRotation = releaseStartRotation * (1f - PawPullMath.easeOutCubic(t))
                toeRelaxation = 0.35f + 0.65f * t
                pawTopPx = basePawTop(listOffsetPx)
                alpha = 1f
                if (elapsed >= PawPullMath.RELEASE_MS) phase = Phase.WAIT
            }
            Phase.WAIT -> {
                val elapsed = now - launchAtMs
                listOffsetPx = restPx()
                pawRotation = PawPullMath.swayAngle(elapsed)
                toeRelaxation = PawPullMath.toeRelax(elapsed)
                pawTopPx = basePawTop(restPx()) + sin(elapsed * 0.004f) * dp(2f)
                if (PawPullMath.shouldStartGrip(now, launchAtMs, finishRequested)) {
                    phase = Phase.GRIP
                    gripAtMs = now
                    gripStartRotation = pawRotation
                    gripAmount = 0f
                    foldAmount = 0f
                    sendGripHaptic()
                }
            }
            Phase.GRIP -> {
                val elapsed = now - gripAtMs
                val t = PawPullMath.gripProgress(elapsed)
                listOffsetPx = restPx()
                gripAmount = t
                foldAmount = t
                toeRelaxation = 1f - t
                pawRotation = gripStartRotation * (1f - t)
                pawTopPx = basePawTop(restPx()) + t * dp(3f)
                alpha = 1f
                if (elapsed >= PawPullMath.GRIP_MS) {
                    phase = Phase.YANK
                    yankAtMs = now
                    yankStartPawTop = pawTopPx
                }
            }
            Phase.YANK -> {
                val elapsed = now - yankAtMs
                val t = PawPullMath.yankProgress(elapsed)
                val exit = PawPullMath.easeInCubic(t)
                listOffsetPx = PawPullMath.yankOffset(restPx(), elapsed, dp(4f))
                pawTopPx = yankStartPawTop +
                    ((safeTopPx - pawHeightPx - dp(36f)) - yankStartPawTop) * exit
                pawRotation = 0f
                gripAmount = 1f - t
                foldAmount = 1f - t
                toeRelaxation = t
                alpha = 1f - t
                if (t >= 1f) {
                    resetState()
                    return
                }
            }
            Phase.CANCEL -> {
                val elapsed = now - cancelAtMs
                val t = PawPullMath.clamp01(elapsed / CANCEL_MS.toFloat())
                val eased = PawPullMath.easeOutCubic(t)
                listOffsetPx = cancelStartOffset * (1f - eased)
                pawTopPx = basePawTop(listOffsetPx) - eased * dp(28f)
                pawRotation = cancelStartRotation * (1f - eased)
                toeRelaxation = 0.2f * (1f - eased)
                gripAmount = 0f
                foldAmount = 0f
                alpha = 1f - eased
                if (t >= 1f) {
                    resetState()
                    return
                }
            }
            else -> return
        }
        updateDrawing()
        dispatchOffset()
        invalidate()
    }

    /** System-animations-off fallback: a small spinner and no paw choreography. */
    private fun renderSimple(now: Long) {
        if (phase != Phase.WAIT && phase != Phase.RELEASE) return
        listOffsetPx = restPx()
        spinnerRotation = ((now - launchAtMs) * 0.36f) % 360f
        alpha = 1f
        if (PawPullMath.shouldStartGrip(now, launchAtMs, finishRequested)) {
            resetState()
            return
        }
        updateDrawing()
        dispatchOffset()
        invalidate()
    }

    private fun resetState() {
        val animator = timelineAnimator
        if (animator != null && animator.isRunning) animator.cancel()
        phase = Phase.IDLE
        simpleMode = false
        refreshing = false
        finishRequested = false
        pullPx = 0f
        listOffsetPx = 0f
        pawTopPx = 0f
        pawRotation = 0f
        toeRelaxation = 0f
        gripAmount = 0f
        foldAmount = 0f
        spinnerRotation = 0f
        gripHapticSent = false
        alpha = 0f
        dispatchOffset()
        invalidate()
    }

    private fun sendGripHaptic() {
        if (gripHapticSent) return
        gripHapticSent = true
        val listener = gripListener
        if (listener != null) listener.invoke()
        else performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun dispatchOffset() {
        offsetListener?.invoke(listOffsetPx)
    }

    /** Rebuilds cached paths only on a frame/state change, never inside onDraw. */
    private fun updateDrawing() {
        if (pawWidthPx <= 0f || pawHeightPx <= 0f) return
        val w = pawWidthPx
        val h = pawHeightPx
        val clench = gripAmount
        val spread = 1f - 0.08f * clench

        pawPath.reset()
        pawPath.moveTo(-w * 0.25f * spread, h * 0.16f)
        pawPath.cubicTo(
            -w * 0.47f * spread, h * 0.03f,
            -w * 0.48f * spread, h * 0.34f,
            -w * 0.38f * spread, h * 0.52f
        )
        pawPath.cubicTo(
            -w * 0.31f * spread, h * 0.65f,
            -w * 0.22f * spread, h * 0.66f,
            -w * 0.18f * spread, h * 0.76f
        )
        pawPath.cubicTo(
            -w * 0.10f * spread, h * 0.88f,
            w * 0.10f * spread, h * 0.88f,
            w * 0.18f * spread, h * 0.76f
        )
        pawPath.cubicTo(
            w * 0.22f * spread, h * 0.66f,
            w * 0.31f * spread, h * 0.65f,
            w * 0.38f * spread, h * 0.52f
        )
        pawPath.cubicTo(
            w * 0.48f * spread, h * 0.34f,
            w * 0.47f * spread, h * 0.03f,
            w * 0.25f * spread, h * 0.16f
        )
        pawPath.cubicTo(
            w * 0.12f * spread, h * 0.08f,
            -w * 0.12f * spread, h * 0.08f,
            -w * 0.25f * spread, h * 0.16f
        )
        pawPath.close()

        highlightPath.reset()
        highlightPath.moveTo(-w * 0.22f, h * 0.18f)
        highlightPath.cubicTo(
            -w * 0.34f, h * 0.25f,
            -w * 0.30f, h * 0.40f,
            -w * 0.18f, h * 0.46f
        )

        for (index in 0 until TOE_COUNT) {
            val direction = TOE_DIRECTION[index]
            val outer = TOE_OUTER[index]
            val relax = toeRelaxation
            val x = TOE_X[index] * w * (1f + 0.08f * relax) -
                direction * w * 0.08f * clench
            val y = h * (0.76f + 0.035f * relax - 0.055f * clench) +
                outer * h * 0.018f
            val toeWidth = w * (0.19f + 0.015f * relax - 0.025f * clench)
            val toeHeight = h * (0.25f - 0.04f * clench)
            toeRects[index].set(
                x - toeWidth / 2f, y - toeHeight / 2f,
                x + toeWidth / 2f, y + toeHeight / 2f
            )
            val insetX = toeWidth * 0.18f
            val insetY = toeHeight * 0.16f
            toeHighlightRects[index].set(
                toeRects[index].left + insetX,
                toeRects[index].top + insetY,
                toeRects[index].right - insetX,
                toeRects[index].bottom - insetY * 1.8f
            )
        }

        val foldOriginY = pawTopPx + h * 0.88f
        val foldLength = dp(16f) + dp(24f) * foldAmount
        for (index in 0 until FOLD_COUNT) {
            val angle = FOLD_ANGLES[index] * (PI / 180.0).toFloat()
            val startX = centerXPx + (index - 2.5f) * dp(2f)
            val endX = centerXPx + sin(angle) * foldLength
            val endY = foldOriginY + cos(angle) * foldLength * 0.45f + dp(4f) * foldAmount
            val path = foldPaths[index]
            path.reset()
            path.moveTo(startX, foldOriginY)
            path.cubicTo(
                startX + sin(angle) * foldLength * 0.25f,
                foldOriginY + dp(5f) * foldAmount,
                endX - sin(angle) * foldLength * 0.18f,
                endY - dp(4f) * foldAmount,
                endX,
                endY
            )
        }

        foldDarkPaint.alpha = ((foldDarkColor ushr 24) * foldAmount).toInt()
            .coerceIn(0, 255)
        foldLightPaint.alpha = ((foldLightColor ushr 24) * foldAmount).toInt()
            .coerceIn(0, 255)

        shadowRect.set(-w * 0.62f, h * 0.62f, w * 0.62f, h * 1.12f)
        spinnerBounds.set(
            centerXPx - dp(14f), safeTopPx + dp(20f),
            centerXPx + dp(14f), safeTopPx + dp(48f)
        )
    }

    private fun updateGeometry() {
        if (width > 0) {
            pawWidthPx = minOf(dp(PAW_WIDTH_DP), (width - dp(24f)).coerceAtLeast(dp(40f)))
        } else {
            pawWidthPx = dp(PAW_WIDTH_DP)
        }
        pawHeightPx = dp(PAW_HEIGHT_DP)
        centerXPx = width / 2f
        pawShader = LinearGradient(
            0f, 0f, 0f, pawHeightPx,
            intArrayOf(pawTopColor, pawBottomColor), null, Shader.TileMode.CLAMP
        )
        shadowShader = RadialGradient(
            0f, pawHeightPx * 0.85f, pawWidthPx * 0.68f,
            intArrayOf(shadowShapePaint.color, Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        pawPaint.shader = pawShader
        shadowPaint.shader = shadowShader
        updateDrawing()
    }

    private fun updateSafeTop() {
        getLocationOnScreen(screenLocation)
        val additional = (desiredTopInsetPx - screenLocation[1]).coerceAtLeast(0)
        if (additional != safeTopPx) {
            safeTopPx = additional
            updateDrawing()
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateSafeTop()
        updateGeometry()
    }

    @Suppress("DEPRECATION")
    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val stableTop = insets.stableInsetTop
        val cutoutTop = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            insets.displayCutout?.safeInsetTop ?: 0
        } else {
            0
        }
        desiredTopInsetPx = maxOf(stableTop, cutoutTop)
        updateSafeTop()
        updateGeometry()
        return insets
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshTheme()
        updateSafeTop()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) stop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            refreshTheme()
            updateSafeTop()
        } else {
            stop()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (phase == Phase.IDLE || alpha <= 0f) return
        if (simpleMode) {
            canvas.save()
            canvas.rotate(spinnerRotation, centerXPx, safeTopPx + dp(34f))
            canvas.drawArc(spinnerBounds, -90f, 270f, false, spinnerPaint)
            canvas.restore()
            return
        }

        // Light and dark streaks share the same cached paths, making the folds
        // readable on dark, black and light themes without theme-specific assets.
        var index = 0
        if (foldAmount > 0f) {
            while (index < FOLD_COUNT) {
                val path = foldPaths[index]
                canvas.drawPath(path, foldDarkPaint)
                canvas.drawPath(path, foldLightPaint)
                index++
            }
        }

        canvas.save()
        canvas.translate(centerXPx, pawTopPx)
        canvas.rotate(pawRotation, 0f, pawHeightPx * 0.45f)

        // A soft offset silhouette plus a radial contact shadow, both cached.
        canvas.save()
        canvas.translate(dp(1.5f), dp(4f))
        canvas.drawPath(pawPath, shadowShapePaint)
        index = 0
        while (index < TOE_COUNT) {
            canvas.drawOval(toeRects[index], shadowShapePaint)
            index++
        }
        canvas.restore()
        canvas.drawOval(shadowRect, shadowPaint)

        canvas.drawPath(pawPath, pawPaint)
        canvas.drawPath(pawPath, outlinePaint)
        index = 0
        while (index < TOE_COUNT) {
            canvas.drawOval(toeRects[index], pawPaint)
            canvas.drawOval(toeRects[index], outlinePaint)
            canvas.drawOval(toeHighlightRects[index], toeHighlightPaint)
            index++
        }
        canvas.drawPath(highlightPath, highlightPaint)
        canvas.restore()
    }

    private fun basePawTop(offset: Float): Float =
        safeTopPx - pawHeightPx + dp(12f) + offset * 0.9f

    private fun restPx(): Float = dp(PawPullMath.REST_DP.toFloat())
    private fun dp(value: Float): Float = value * density
    private fun animationsEnabled(): Boolean = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f
    }.getOrDefault(true)

    private companion object {
        const val FRAME_MS = 16L
        const val CANCEL_MS = 220L
        const val PAW_WIDTH_DP = 76f
        const val PAW_HEIGHT_DP = 88f
        const val TOE_COUNT = 4
        const val FOLD_COUNT = 6
        val TOE_X = floatArrayOf(-0.30f, -0.10f, 0.10f, 0.30f)
        val TOE_DIRECTION = floatArrayOf(-1f, -1f, 1f, 1f)
        val TOE_OUTER = floatArrayOf(1f, 0f, 0f, 1f)
        val FOLD_ANGLES = floatArrayOf(-68f, -42f, -16f, 16f, 42f, 68f)
        const val PI = kotlin.math.PI
    }
}
