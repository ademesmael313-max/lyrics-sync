package com.lyricssync.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.lyricssync.app.lrc.LyricLine
import kotlin.math.abs

/**
 * Draws the lyric sheet like a karaoke screen: the active line is bright and
 * large, the others fade with distance. The playhead sits at ~1/3 height so
 * upcoming words stay readable.
 *
 * Lines are painted directly instead of recycled rows - a few hundred lines are
 * cheap to draw and it keeps scroll animation, taps and jumps simple.
 */
class SyncView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onLineTapped: ((Int) -> Unit)? = null
    var onLineLongPressed: ((Int) -> Unit)? = null

    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -1
    private var progress = 0f

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private val rowHeight get() = dp(58f)

    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val chipFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val chipText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val activeColor = context.getColor(R.color.lyric_active)
    private val idleColor = context.getColor(R.color.lyric_idle)
    private val accentColor = context.getColor(R.color.accent)
    private val stampColor = context.getColor(R.color.lyric_stamp)

    /** Pixels the sheet has been pulled up/down relative to the base position. */
    private var scrollOffset = 0f
    private var scrollAnimating = false
    private var followPlayback = true

    /** When false, a manual scroll stays where the user left it. */
    var autoFollow = true

    private val gesture = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val index = indexAt(e.y)
            if (index in lines.indices) onLineTapped?.invoke(index)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val index = indexAt(e.y)
            if (index in lines.indices) onLineLongPressed?.invoke(index)
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            stopAnimation()
            followPlayback = false
            scrollOffset -= dy
            clampOffset()
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean = true
    })

    fun setLines(lines: List<LyricLine>) {
        this.lines = lines
        this.activeIndex = -1
        this.followPlayback = true
        this.scrollOffset = 0f
        invalidate()
    }

    fun setProgress(fraction: Float) {
        progress = fraction.coerceIn(0f, 1f)
        invalidate()
    }

    /** Highlights [index] and glides it to the playhead. */
    fun focusLine(index: Int, smooth: Boolean = true) {
        val changed = index != activeIndex
        activeIndex = index
        if (!changed && scrollAnimating) return
        if (smooth && followPlayback) startAnimation() else {
            scrollOffset = 0f
            invalidate()
        }
    }

    /** Re-attaches the sheet to the playhead after manual scrolling. */
    fun resumeFollow() {
        if (followPlayback) return
        followPlayback = true
        startAnimation()
    }

    private fun startAnimation() {
        if (scrollAnimating) return
        scrollAnimating = true
        postOnAnimation(animStep)
    }

    private fun stopAnimation() {
        scrollAnimating = false
        removeCallbacks(animStep)
    }

    private val animStep = object : Runnable {
        override fun run() {
            val delta = -scrollOffset
            if (abs(delta) < 1f) {
                scrollOffset = 0f
                scrollAnimating = false
                invalidate()
                return
            }
            scrollOffset += delta * 0.2f
            invalidate()
            postOnAnimation(this)
        }
    }

    private fun clampOffset() {
        val limit = rowHeight * 2f
        scrollOffset = scrollOffset.coerceIn(-limit, limit)
    }

    private fun indexAt(y: Float): Int {
        val anchor = height * ANCHOR
        return Math.round((y - anchor - scrollOffset) / rowHeight)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled = gesture.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (autoFollow) postDelayed({ resumeFollow() }, 1800)
        }
        return handled || super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val anchor = height * ANCHOR
        val w = width.toFloat()

        if (lines.isEmpty()) {
            drawEmptyState(canvas, w, anchor)
            return
        }

        val activeRow = activeIndex.toFloat()

        for (i in lines.indices) {
            val line = lines[i]
            val y = anchor + i * rowHeight + scrollOffset
            if (y < -rowHeight || y > height + rowHeight) continue

            val distance = abs(i - activeRow)
            val isActive = i == activeIndex

            body.textSize = (if (isActive) dp(23f) else dp(17f)) - dp((distance * 0.9f).coerceAtMost(4f))
            body.color = blend(idleColor, activeColor, closeness(distance))
            canvas.drawText(line.text.ifBlank { "\u266A" }, w / 2f, y, body)

            if (!line.isTimed) drawStampChip(canvas, w, y)

            if (isActive) {
                stroke.strokeWidth = dp(2.5f)
                stroke.color = accentColor
                val width = w * 0.16f
                val left = w / 2f - width / 2f
                val top = y + dp(13f)
                canvas.drawRoundRect(RectF(left, top, left + width, top + dp(2.5f)), dp(2f), dp(2f), stroke)
            }
        }

        drawProgressRail(canvas, w)
    }

    private fun drawStampChip(canvas: Canvas, w: Float, y: Float) {
        val label = "unstamped"
        chipText.textSize = dp(10f)
        chipText.color = stampColor
        val half = (chipText.measureText(label) + dp(16f)) / 2f
        val rect = RectF(w / 2f - half, y + dp(7f), w / 2f + half, y + dp(24f))
        chipFill.color = accentColor and 0x33FFFFFF
        canvas.drawRoundRect(rect, dp(8f), dp(8f), chipFill)
        val baseline = rect.centerY() - (chipText.descent() + chipText.ascent()) / 2f
        canvas.drawText(label, w / 2f, baseline, chipText)
    }

    private fun drawProgressRail(canvas: Canvas, w: Float) {
        val top = dp(10f)
        val left = dp(18f)
        val right = w - dp(18f)
        stroke.strokeWidth = dp(2f)
        stroke.color = idleColor and 0x40FFFFFF
        canvas.drawLine(left, top, right, top, stroke)
        stroke.color = accentColor
        canvas.drawLine(left, top, left + (right - left) * progress, top, stroke)
    }

    private fun drawEmptyState(canvas: Canvas, w: Float, anchor: Float) {
        body.textSize = dp(18f)
        body.color = idleColor
        canvas.drawText("No lyrics yet", w / 2f, anchor - dp(6f), body)
        body.textSize = dp(14f)
        canvas.drawText("Tap  Edit lyrics  to paste or write lines", w / 2f, anchor + dp(24f), body)
    }

    private fun closeness(distance: Float): Float = (1f - distance / 3.2f).coerceIn(0f, 1f)

    private fun blend(from: Int, to: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun channel(shift: Int): Int {
            val a = (from shr shift) and 0xFF
            val b = (to shr shift) and 0xFF
            return (a + (b - a) * k).toInt().coerceIn(0, 255)
        }
        val alpha = (255 * (0.42f + 0.58f * k)).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private companion object {
        const val ANCHOR = 0.34f
    }
}
