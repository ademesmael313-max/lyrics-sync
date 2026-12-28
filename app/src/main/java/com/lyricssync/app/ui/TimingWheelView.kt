package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import com.lyricssync.app.lrc.LyricTiming
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A horizontal, stepped lyric-offset wheel drawn entirely with Canvas.
 *
 * The visual scroll position is continuous while a finger or fling is moving;
 * the committed value is always quantized by [LyricTiming]. Paints and tick
 * geometry are reused, and [onDraw] uses a while-loop rather than allocating
 * ranges, lists, labels, or other objects on every frame.
 */
class TimingWheelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onOffsetChanged: ((Long) -> Unit)? = null

    val offsetMs: Long get() = offsetStep * LyricTiming.STEP_MS

    private val density = resources.displayMetrics.density
    private val scroller = OverScroller(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFlingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private val maxFlingVelocity = ViewConfiguration.get(context).scaledMaximumFlingVelocity

    private var pixelsPerStep = 32f * density
    private var scrollPx = 0f
    private var offsetStep = 0
    private var downX = 0f
    private var downScrollPx = 0f
    private var tracking = false
    private var moved = false
    private var animating = false
    private var velocityTracker: VelocityTracker? = null

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = density
    }
    private val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * density
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * density
    }

    init {
        refreshColors()
        isClickable = true
        isFocusable = true
    }

    private val minStep: Int get() = (LyricTiming.MIN_WHEEL_OFFSET_MS / LyricTiming.STEP_MS).toInt()
    private val maxStep: Int get() = (LyricTiming.MAX_WHEEL_OFFSET_MS / LyricTiming.STEP_MS).toInt()
    private val minScrollPx: Float get() = minStep * pixelsPerStep
    private val maxScrollPx: Float get() = maxStep * pixelsPerStep

    private fun refreshColors() {
        // The wheel has its own dark surface in both app themes.
        tickPaint.color = 0xFF9AA5B6.toInt()
        majorTickPaint.color = 0xFFEDF1F7.toInt()
        centerPaint.color = 0xFFFF5C8A.toInt()
    }

    /** Set a value programmatically without emitting a wheel haptic by default. */
    fun setOffsetMs(offsetMs: Long, notify: Boolean = false) {
        val stepped = LyricTiming.quantize(offsetMs)
        val newStep = (stepped / LyricTiming.STEP_MS).toInt()
        val changed = newStep != offsetStep
        scroller.abortAnimation()
        animating = false
        offsetStep = newStep
        scrollPx = offsetStep * pixelsPerStep
        if (notify && changed) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onOffsetChanged?.invoke(this.offsetMs)
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshColors()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        scroller.abortAnimation()
        animating = false
        pixelsPerStep = (w / 9f).coerceAtLeast(24f * density)
        scrollPx = offsetStep * pixelsPerStep
        invalidate()
    }

    private fun updateFromScroll() {
        val newStep = Math.round(scrollPx / pixelsPerStep).toInt().coerceIn(minStep, maxStep)
        if (newStep == offsetStep) return
        offsetStep = newStep
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onOffsetChanged?.invoke(offsetMs)
    }

    private fun settleToStep() {
        val targetStep = Math.round(scrollPx / pixelsPerStep).toInt().coerceIn(minStep, maxStep)
        val targetPx = targetStep * pixelsPerStep
        if (!animationsEnabled() || abs(targetPx - scrollPx) < 0.5f) {
            animating = false
            scrollPx = targetPx
            updateFromScroll()
            invalidate()
            return
        }
        animating = true
        scroller.startScroll(
            scrollPx.roundToInt(), 0,
            (targetPx - scrollPx).roundToInt(), 0,
            SETTLE_MS
        )
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        super.computeScroll()
        if (!animating) return
        if (scroller.computeScrollOffset()) {
            scrollPx = scroller.currX.toFloat()
            updateFromScroll()
            invalidate()
            postInvalidateOnAnimation()
        } else {
            // A fling can finish between grid points. Settle through the same
            // short animation as a drag release, then emit the final step once.
            scrollPx = scroller.currX.toFloat()
            animating = false
            settleToStep()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.abortAnimation()
                animating = false
                downX = event.x
                downScrollPx = scrollPx
                tracking = true
                moved = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                velocityTracker?.addMovement(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                if (!tracking) return false
                val dx = event.x - downX
                if (!moved && abs(dx) > touchSlop) moved = true
                if (moved) {
                    scrollPx = (downScrollPx + dx).coerceIn(minScrollPx, maxScrollPx)
                    updateFromScroll()
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(event)
                val tracker = velocityTracker
                tracker?.computeCurrentVelocity(1_000, maxFlingVelocity.toFloat())
                val velocityX = tracker?.xVelocity ?: 0f
                tracker?.recycle()
                velocityTracker = null
                tracking = false
                if (!moved) {
                    performClick()
                    settleToStep()
                } else if (animationsEnabled() && abs(velocityX) > minFlingVelocity.toFloat()) {
                    animating = true
                    scroller.fling(
                        scrollPx.roundToInt(), 0,
                        velocityX.roundToInt(), 0,
                        minScrollPx.roundToInt(), maxScrollPx.roundToInt(),
                        0, 0
                    )
                    postInvalidateOnAnimation()
                } else {
                    settleToStep()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                tracking = false
                settleToStep()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val delta = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> -LyricTiming.STEP_MS
            KeyEvent.KEYCODE_DPAD_RIGHT -> LyricTiming.STEP_MS
            else -> 0L
        }
        if (delta != 0L) {
            setOffsetMs(offsetMs + delta, notify = true)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val center = width / 2f
        val top = height * 0.22f
        val bottom = height * 0.78f
        var step = ((scrollPx - center) / pixelsPerStep).toInt() - 1
        val last = ((scrollPx + center) / pixelsPerStep).toInt() + 1
        while (step <= last) {
            if (step >= minStep && step <= maxStep) {
                val x = center + step * pixelsPerStep - scrollPx
                val major = step % 10 == 0
                val paint = if (major) majorTickPaint else tickPaint
                val tickTop = if (major) top else top + height * 0.12f
                canvas.drawLine(x, tickTop, x, bottom, paint)
            }
            step++
        }
        canvas.drawLine(center, top - density * 4f, center, bottom + density * 4f, centerPaint)
    }

    override fun onDetachedFromWindow() {
        velocityTracker?.recycle()
        velocityTracker = null
        scroller.abortAnimation()
        animating = false
        super.onDetachedFromWindow()
    }

    private fun animationsEnabled(): Boolean = runCatching {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f
    }.getOrDefault(true)

    private companion object {
        const val SETTLE_MS = 180
    }
}
