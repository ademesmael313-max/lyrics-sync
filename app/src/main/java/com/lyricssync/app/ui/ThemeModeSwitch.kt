package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The small theme switch in the Settings header.
 *
 * This view deliberately does not own an animator. [InkThemeTransition] drives its
 * progress from the same animator as the ink wipe, keeping the switch and the
 * theme change on one clock. Dark and AMOLED have the thumb on the right and a
 * moon; Light has the thumb on the left and a sun.
 */
class ThemeModeSwitch @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val trackBounds = RectF()
    private val thumbBounds = RectF()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(1.4f)
    }

    private var restingMode = 0
    private var fromMode = 0
    private var toMode = 0
    private var inTransition = false
    private var progress = 1f
    private var fromColors = Theme.colors(context, 0)
    private var toColors = fromColors

    init {
        isClickable = true
        isFocusable = true
        updateDescription()
    }

    /** Set a resting state without starting motion. */
    fun setMode(mode: Int, colors: Theme.Colors) {
        restingMode = mode
        fromMode = mode
        toMode = mode
        fromColors = colors
        toColors = colors
        inTransition = false
        progress = 1f
        updateDescription()
        invalidate()
    }

    /** Set the old/new states and the 0..1 progress of the switch portion. */
    fun setTransition(
        fromMode: Int,
        toMode: Int,
        fromColors: Theme.Colors,
        toColors: Theme.Colors,
        progress: Float
    ) {
        this.fromMode = fromMode
        this.toMode = toMode
        this.fromColors = fromColors
        this.toColors = toColors
        this.progress = progress.coerceIn(0f, 1f)
        inTransition = true
        contentDescription = "Changing theme"
        invalidate()
    }

    fun setProgress(value: Float) {
        progress = value.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = dp(58) + paddingLeft + paddingRight
        val desiredHeight = dp(36) + paddingTop + paddingBottom
        setMeasuredDimension(
            resolveSize(maxOf(desiredWidth, suggestedMinimumWidth), widthMeasureSpec),
            resolveSize(maxOf(desiredHeight, suggestedMinimumHeight), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val eased = smooth(progress)
        val fromLight = fromMode == LIGHT_MODE
        val toLight = toMode == LIGHT_MODE
        val lightAmount = when {
            !inTransition -> if (restingMode == LIGHT_MODE) 1f else 0f
            fromLight && !toLight -> 1f - eased
            !fromLight && toLight -> eased
            fromLight -> 1f
            else -> 0f
        }

        val trackHeight = dp(30f)
        val trackTop = (height - trackHeight) / 2f
        trackBounds.set(dp(1f), trackTop, width - dp(1f), trackTop + trackHeight)
        trackPaint.color = blend(fromColors.surfaceAlt, toColors.surfaceAlt, eased)
        canvas.drawRoundRect(
            trackBounds,
            trackBounds.height() / 2f,
            trackBounds.height() / 2f,
            trackPaint
        )

        val radius = dp(11f)
        val centerY = height / 2f
        val left = trackBounds.left + dp(4f) + radius
        val right = trackBounds.right - dp(4f) - radius
        val thumbX = lerp(left, right, 1f - lightAmount)
        val stretch = if (inTransition) sin(PI * progress).toFloat() * dp(5f) else 0f
        val thumbRadiusX = radius + stretch
        val thumbRadiusY = radius - stretch * 0.12f
        thumbBounds.set(
            thumbX - thumbRadiusX,
            centerY - thumbRadiusY,
            thumbX + thumbRadiusX,
            centerY + thumbRadiusY
        )
        thumbPaint.color = blend(DARK_THUMB, LIGHT_THUMB, lightAmount)
        canvas.drawOval(thumbBounds, thumbPaint)

        drawIcon(canvas, thumbX, centerY, lightAmount)
    }

    private fun drawIcon(canvas: Canvas, x: Float, y: Float, lightAmount: Float) {
        if (!inTransition) {
            if (restingMode == LIGHT_MODE) drawSun(canvas, x, y, 1f)
            else drawMoon(canvas, x, y, 1f)
            return
        }

        val fromLight = fromMode == LIGHT_MODE
        val toLight = toMode == LIGHT_MODE
        // A dark-to-dark picker change keeps the moon; a light-to-light change
        // keeps the sun. Only a lightness change morphs the icon.
        if (fromLight == toLight) {
            if (fromLight) drawSun(canvas, x, y, 1f) else drawMoon(canvas, x, y, 1f)
            return
        }

        val firstHalf = smooth((progress * 2f).coerceIn(0f, 1f))
        val secondHalf = smooth(((progress - 0.5f) * 2f).coerceIn(0f, 1f))
        val sunScale = if (toLight) secondHalf else 1f - firstHalf
        val moonScale = if (toLight) 1f - firstHalf else secondHalf
        if (sunScale > 0.01f) drawSun(canvas, x, y, sunScale)
        if (moonScale > 0.01f) drawMoon(canvas, x, y, moonScale)

        // At the midpoint both icons are dots, making the morph read as a liquid
        // opening rather than a crossfade between two unrelated glyphs.
        val dot = 1f - abs(progress * 2f - 1f)
        if (dot > 0.01f) {
            iconPaint.color = blend(SUN_COLOR, MOON_COLOR, lightAmount).withAlpha(dot)
            canvas.drawCircle(x, y, dp(2f) * dot, iconPaint)
        }
    }

    private fun drawSun(canvas: Canvas, x: Float, y: Float, scale: Float) {
        if (scale <= 0.01f) return
        iconPaint.color = SUN_COLOR.withAlpha(scale)
        rayPaint.color = SUN_COLOR.withAlpha(scale)
        canvas.drawCircle(x, y, dp(3.8f) * scale, iconPaint)
        val inner = dp(6.2f) * scale
        val outer = dp(9.2f) * scale
        for (index in 0 until SUN_RAYS) {
            val angle = index * (2f * PI.toFloat() / SUN_RAYS)
            val cosine = cos(angle)
            val sine = sin(angle)
            canvas.drawLine(
                x + cosine * inner,
                y + sine * inner,
                x + cosine * outer,
                y + sine * outer,
                rayPaint
            )
        }
    }

    private fun drawMoon(canvas: Canvas, x: Float, y: Float, scale: Float) {
        if (scale <= 0.01f) return
        iconPaint.color = MOON_COLOR.withAlpha(scale)
        val radius = dp(6.4f) * scale
        canvas.drawCircle(x, y, radius, iconPaint)
        // Painting the thumb colour over the moon leaves a crescent without a
        // second canvas layer or a destructive CLEAR operation on the screen.
        canvas.drawCircle(
            x + dp(2.8f) * scale,
            y - dp(1.8f) * scale,
            dp(5.4f) * scale,
            thumbPaint
        )
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = (if (inTransition) toMode else restingMode) == LIGHT_MODE
    }

    override fun performClick(): Boolean = super.performClick()

    private fun updateDescription() {
        contentDescription = when (restingMode) {
            LIGHT_MODE -> "Light theme"
            1 -> "Black theme"
            else -> "Dark theme"
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dp(value: Float): Float = value * density

    private fun smooth(value: Float): Float {
        val x = value.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun lerp(start: Float, end: Float, amount: Float): Float =
        start + (end - start) * amount

    private fun blend(start: Int, end: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        val startAlpha = (start ushr 24) and 0xFF
        val endAlpha = (end ushr 24) and 0xFF
        val alpha = startAlpha + ((endAlpha - startAlpha) * t).toInt()
        val red = ((start ushr 16) and 0xFF) + ((((end ushr 16) and 0xFF) - ((start ushr 16) and 0xFF)) * t).toInt()
        val green = ((start ushr 8) and 0xFF) + ((((end ushr 8) and 0xFF) - ((start ushr 8) and 0xFF)) * t).toInt()
        val blue = (start and 0xFF) + ((((end and 0xFF) - (start and 0xFF)) * t).toInt())
        return ((alpha and 0xFF) shl 24) or
            ((red and 0xFF) shl 16) or
            ((green and 0xFF) shl 8) or
            (blue and 0xFF)
    }

    private fun Int.withAlpha(multiplier: Float): Int {
        val alpha = (((this ushr 24) and 0xFF) * multiplier.coerceIn(0f, 1f)).toInt()
        return (this and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)
    }

    private companion object {
        const val LIGHT_MODE = 2
        const val SUN_RAYS = 8
        val DARK_THUMB = 0xFF252A33.toInt()
        val LIGHT_THUMB = 0xFFF8FAFC.toInt()
        val SUN_COLOR = 0xFFF6C85F.toInt()
        val MOON_COLOR = 0xFFEDF1F7.toInt()
    }
}
