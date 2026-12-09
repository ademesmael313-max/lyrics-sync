package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import com.lyricssync.app.player.LyricMemory

/**
 * The "played here before" pill: a tiny clock and the play count, sitting on the
 * active lyric line rather than beside it, so it reads as a note about *this* line.
 *
 * Two shapes in one view: the pill itself ([MemoryChip.setMemory]) and, when a track
 * has a memory photo pinned, a small rounded thumbnail that peeks in from the margin
 * with a feathered edge ([MemoryChip.setPhoto]). Both fade with [alpha] driven by the
 * caller, so a line change animates them out instead of popping.
 */
class MemoryChip @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11.5f * resources.displayMetrics.density
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        color = 0xFFE9EDF5.toInt()
    }
    private val clock = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        color = 0xFFB9C2D4.toInt()
    }
    private val photoPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val feather = Paint(Paint.ANTI_ALIAS_FLAG)
    private val photoRect = RectF()

    private var label: String? = null
    private var photo: Bitmap? = null
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    /** Gap between the pill and the photo chip, in px. */
    private val gap = dp(8f)

    /**
     * Shows "Played here before ×N" for a line. [count] below
     * [LyricMemory.MIN_SHOWS] clears the pill: a first listen is not a memory.
     */
    /**
     * The "Played here before ×N" pill is gone: a play counter stamped over the
     * lyrics is noise during the one activity the screen exists for. The lyric-memory
     * *photo* (below) is unaffected — that is a memory of a moment, not a tally.
     * The method stays so existing callers do not need to change; it simply clears.
     */
    fun setMemory(count: Int) {
        if (label != null) {
            label = null
            requestLayout()
            invalidate()
        }
    }

    /** Pins a memory photo; null removes the chip. */
    fun setPhoto(bitmap: Bitmap?) {
        photo = bitmap
        requestLayout()
        invalidate()
    }

    val hasContent: Boolean get() = label != null || photo != null

    private fun pillWidth(): Float {
        val caption = label ?: return 0f
        return text.measureText(caption) + dp(34f)
    }

    private fun textLayout(): Paint = text

    private fun photoSize(): Float = if (photo == null) 0f else dp(PHOTO_DP)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = (pillWidth() + (if (photo != null) gap + photoSize() else 0f)).toInt()
        val height = maxOf(if (label != null) dp(24f) else 0f, photoSize()).toInt()
        setMeasuredDimension(width.coerceAtLeast(0), height.coerceAtLeast(0))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        var x = 0f
        val centreY = height / 2f

        label?.let { caption ->
            val w = pillWidth()
            val h = dp(24f)
            val rect = RectF(x, centreY - h / 2f, x + w, centreY + h / 2f)
            pill.color = 0x33FFFFFF
            canvas.drawRoundRect(rect, h / 2f, h / 2f, pill)
            pill.color = 0x1FFFFFFF
            pill.style = Paint.Style.STROKE
            pill.strokeWidth = dp(0.8f)
            canvas.drawRoundRect(rect, h / 2f, h / 2f, pill)
            pill.style = Paint.Style.FILL

            // Clock: a circle with two hands, at 11 dp.
            val cx = rect.left + dp(12f)
            val r = dp(4.4f)
            canvas.drawCircle(cx, centreY, r, clock)
            canvas.drawLine(cx, centreY, cx, centreY - r * 0.6f, clock)
            canvas.drawLine(cx, centreY, cx + r * 0.5f, centreY, clock)

            val baseline = centreY - (text.ascent() + text.descent()) / 2f
            canvas.drawText(caption, rect.left + dp(21f), baseline, textLayout())
            x += w
        }

        photo?.let { bitmap ->
            if (x > 0f) x += gap
            val size = photoSize()
            photoRect.set(x, centreY - size / 2f, x + size, centreY + size / 2f)
            photoPaint.shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(photoRect, dp(9f), dp(9f), photoPaint)
            // Feathered inner edge: the photo melts into the sheet instead of
            // ending on a hard corner.
            feather.shader = LinearGradient(
                photoRect.left, 0f, photoRect.left + size * 0.42f, 0f,
                intArrayOf(0xCC0A0B0F.toInt(), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(
                photoRect.left, photoRect.top,
                photoRect.left + size * 0.42f, photoRect.bottom, dp(9f), dp(9f), feather
            )
        }
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean =
        if (!hasContent) false else super.onTouchEvent(event)

    private companion object {
        /** Memory photo thumbnail, in dp. */
        const val PHOTO_DP = 34f
    }
}
