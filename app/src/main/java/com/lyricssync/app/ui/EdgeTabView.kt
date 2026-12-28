package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** A thin, glowing edge tab. It is separate from PILL, LINE, and CARD. */
class EdgeTabView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        strokeWidth = density
        strokeCap = Paint.Cap.ROUND
    }
    private var accent = 0xFF7C5CFF.toInt()
    private var side = MagneticEdgeMath.Side.LEFT

    init {
        setWillNotDraw(false)
        isClickable = true
        isFocusable = true
        setMinimumHeight((48 * density).toInt())
        setMinimumWidth((32 * density).toInt())
    }

    fun setAccent(color: Int) {
        if (accent == color) return
        accent = color
        invalidate()
    }

    fun setSide(value: MagneticEdgeMath.Side) {
        if (side == value) return
        side = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 2f || h <= 2f) return
        val radius = w / 2f
        glowPaint.color = withAlpha(accent, 52)
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, glowPaint)
        bodyPaint.color = withAlpha(accent, 215)
        canvas.drawRoundRect(2f, 2f, w - 2f, h - 2f, radius, radius, bodyPaint)

        // A small inward chevron makes the tab's restore direction legible.
        val direction = if (side == MagneticEdgeMath.Side.LEFT) 1f else -1f
        val centerX = w * 0.5f
        val centerY = h * 0.5f
        val reach = w * 0.20f
        val rise = h * 0.08f
        canvas.drawLine(
            centerX - direction * reach, centerY - rise,
            centerX + direction * reach, centerY,
            markPaint
        )
        canvas.drawLine(
            centerX + direction * reach, centerY,
            centerX - direction * reach, centerY + rise,
            markPaint
        )
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)
}
