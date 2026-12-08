package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Vertical equalizer band: a hairline track with a pill thumb, the way the
 * reference equalizer draws its bands.
 *
 * Drag anywhere on the column to set the gain; the thumb is also grabbable.
 * A light haptic tick fires on every whole dB so the curve can be tuned without
 * looking at the numbers. Values are snapped to 0.5 dB.
 */
class EqBandSlider @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var minDb: Float = -12f
    var maxDb: Float = 12f

    var valueDb: Float = 0f
        set(value) {
            field = value.coerceIn(minDb, maxDb)
            invalidate()
        }

    var onValueChanged: ((Float) -> Unit)? = null

    var accentColor: Int = 0xFFFF5C8A.toInt()
        set(value) { field = value; invalidate() }

    var trackColor: Int = 0x33FFFFFF
        set(value) { field = value; invalidate() }

    var thumbColor: Int = 0xFFFFFFFF.toInt()
        set(value) { field = value; invalidate() }

    var label: String = ""
        set(value) { field = value; contentDescription = "Band $value" }

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val thumbFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.4f)
    }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(1.4f)
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val thumbRect = RectF()
    private var dragging = false
    private var lastDetent = Int.MIN_VALUE

    private val topInset get() = dp(10f)
    private val bottomInset get() = dp(10f)
    private val thumbWidth get() = dp(30f)
    private val thumbHeight get() = dp(54f)

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(40f).toInt(), widthMeasureSpec)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val height = if (heightMode == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            resolveSize(dp(260f).toInt(), heightMeasureSpec)
        }
        setMeasuredDimension(width, height)
    }

    private fun yFor(db: Float): Float {
        val fraction = ((db - minDb) / (maxDb - minDb)).coerceIn(0f, 1f)
        return height - bottomInset - fraction * (height - topInset - bottomInset)
    }

    private fun dbFor(y: Float): Float {
        val usable = (height - topInset - bottomInset).coerceAtLeast(1f)
        val fraction = ((height - bottomInset - y) / usable).coerceIn(0f, 1f)
        return minDb + fraction * (maxDb - minDb)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val centreX = width / 2f
        val thumbY = yFor(valueDb)
        val zeroY = yFor(0f.coerceIn(minDb, maxDb))

        trackPaint.color = trackColor
        canvas.drawLine(centreX, topInset, centreX, height - bottomInset, trackPaint)

        // Gain from the 0 dB line out to the thumb, so cut/boost is obvious.
        fillPaint.color = if (dragging) accentColor else Theme.withAlpha(accentColor, 0xB0)
        if (abs(thumbY - zeroY) > dp(0.5f)) {
            canvas.drawLine(centreX, zeroY, centreX, thumbY, fillPaint)
        }

        val halfWidth = thumbWidth / 2f
        val halfHeight = thumbHeight / 2f
        thumbRect.set(
            centreX - halfWidth,
            thumbY - halfHeight,
            centreX + halfWidth,
            thumbY + halfHeight
        )

        if (dragging) {
            glowPaint.color = Theme.withAlpha(accentColor, 0x33)
            canvas.drawRoundRect(
                centreX - halfWidth - dp(3f),
                thumbY - halfHeight - dp(3f),
                centreX + halfWidth + dp(3f),
                thumbY + halfHeight + dp(3f),
                halfWidth + dp(3f),
                halfWidth + dp(3f),
                glowPaint
            )
        }

        thumbFill.color = Theme.withAlpha(accentColor, if (dragging) 0x2A else 0x12)
        canvas.drawRoundRect(thumbRect, halfWidth, halfWidth, thumbFill)

        thumbStroke.color = if (dragging) accentColor else Theme.withAlpha(thumbColor, 0x99)
        canvas.drawRoundRect(thumbRect, halfWidth, halfWidth, thumbStroke)

        dashPaint.color = if (dragging) accentColor else Theme.withAlpha(thumbColor, 0xCC)
        canvas.drawLine(
            centreX - dp(7f),
            thumbY,
            centreX + dp(7f),
            thumbY,
            dashPaint
        )

        // A short accent stub at 0 dB keeps the neutral line readable.
        if (!dragging) {
            dashPaint.color = Theme.withAlpha(trackColor, 0xCC)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                lastDetent = Int.MIN_VALUE
                updateValue(event.y)
                animate().scaleX(1.04f).setDuration(90L).start()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                updateValue(event.y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false
                updateValue(event.y)
                dragging = false
                animate().scaleX(1f).setDuration(140L).start()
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

    private fun updateValue(y: Float) {
        val raw = dbFor(y)
        val snapped = (raw * 2f).roundToInt() / 2f
        if (snapped == valueDb) return
        val detent = snapped.roundToInt()
        if (detent != lastDetent) {
            lastDetent = detent
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        valueDb = snapped
        onValueChanged?.invoke(valueDb)
    }
}
