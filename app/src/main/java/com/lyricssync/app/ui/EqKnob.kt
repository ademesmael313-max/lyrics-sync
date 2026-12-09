package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Round knob with a 270° arc, matching the bass/surround controls on the
 * reference equalizer. Drag up or down to turn it; the arc and pointer follow
 * the value and a tick is felt at every step.
 *
 * Values are normalised: 0 at the far left, 1 at the far right. The centre
 * (0.5) is the detent for controls that are neutral in the middle.
 */
class EqKnob @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var value: Float = 0f
        set(newValue) {
            val clamped = newValue.coerceIn(0f, 1f)
            if (clamped == field) return
            field = clamped
            invalidate()
        }

    var onValueChanged: ((Float) -> Unit)? = null

    var accentColor: Int = 0xFFFF5C8A.toInt()
        set(value) { field = value; invalidate() }

    var trackColor: Int = 0x33FFFFFF
        set(value) { field = value; invalidate() }

    var faceColor: Int = 0xFF141A22.toInt()
        set(value) { field = value; invalidate() }

    var label: String = ""
        set(value) { field = value; contentDescription = value }

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.6f)
        strokeCap = Paint.Cap.ROUND
    }
    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pointerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val arcRect = RectF()
    private var dragging = false
    private var downY = 0f
    private var startValue = 0f
    private var lastStep = Int.MIN_VALUE

    private val startAngle = 135f
    private val sweep = 270f

    init {
        isClickable = true
        isFocusable = true
    }

    /**
     * Turns the knob to [target] over [durationMs] instead of teleporting, so a
     * restored session or a reset reads as the knob being swept. Eased out with a
     * slight overshoot, which is how a real detented knob settles.
     */
    fun sweepTo(target: Float, durationMs: Long = 520L, startDelayMs: Long = 0L) {
        val to = target.coerceIn(0f, 1f)
        sweepAnimator?.cancel()
        if (!isAttachedToWindow) {
            value = to
            return
        }
        sweepAnimator = android.animation.ValueAnimator.ofFloat(value, to).apply {
            duration = durationMs
            startDelay = startDelayMs
            interpolator = android.view.animation.OvershootInterpolator(1.1f)
            addUpdateListener { animator ->
                // Assign through the setter so listeners stay in step with the
                // visual sweep; `syncing` in the activity suppresses the echo.
                value = (animator.animatedValue as Float).coerceIn(0f, 1f)
            }
            start()
        }
    }

    /** True while [sweepTo] is running, so callers can avoid double-writing. */
    val sweeping: Boolean get() = sweepAnimator?.isRunning == true

    private var sweepAnimator: android.animation.ValueAnimator? = null

    override fun onDetachedFromWindow() {
        sweepAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = resolveSize(dp(132f).toInt(), widthMeasureSpec)
        val height = resolveSize(size, heightMeasureSpec)
        setMeasuredDimension(minOf(size, height), minOf(size, height))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val radius = minOf(width, height) / 2f - dp(4f)
        if (radius <= 0f) return
        val centreX = width / 2f
        val centreY = height / 2f
        arcRect.set(centreX - radius, centreY - radius, centreX + radius, centreY + radius)

        if (dragging) {
            glowPaint.color = Theme.withAlpha(accentColor, 0x22)
            canvas.drawCircle(centreX, centreY, radius + dp(3f), glowPaint)
        }

        facePaint.color = faceColor
        canvas.drawCircle(centreX, centreY, radius - dp(3f), facePaint)

        trackPaint.color = trackColor
        canvas.drawArc(arcRect, startAngle, sweep, false, trackPaint)

        arcPaint.color = accentColor
        canvas.drawArc(arcRect, startAngle, sweep * value, false, arcPaint)

        val angle = Math.toRadians((startAngle + sweep * value).toDouble())
        val inner = radius * 0.38f
        val outer = radius * 0.68f
        pointerPaint.color = accentColor
        canvas.drawLine(
            centreX + (cos(angle) * inner).toFloat(),
            centreY + (sin(angle) * inner).toFloat(),
            centreX + (cos(angle) * outer).toFloat(),
            centreY + (sin(angle) * outer).toFloat(),
            pointerPaint
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                downY = event.y
                startValue = value
                lastStep = (value * 100).roundToInt()
                parent?.requestDisallowInterceptTouchEvent(true)
                animate().scaleX(1.05f).scaleY(1.05f).setDuration(90L).start()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                // A full knob turn takes about 260 dp of vertical travel.
                val travel = dp(260f).coerceAtLeast(1f)
                val delta = (downY - event.y) / travel
                val next = (startValue + delta).coerceIn(0f, 1f)
                setFromTouch(next)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false
                dragging = false
                animate().scaleX(1f).scaleY(1f).setDuration(150L).start()
                performClick()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun setFromTouch(next: Float) {
        val step = (next * 100).roundToInt()
        if (step == lastStep) return
        lastStep = step
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        value = next
        onValueChanged?.invoke(value)
    }
}
