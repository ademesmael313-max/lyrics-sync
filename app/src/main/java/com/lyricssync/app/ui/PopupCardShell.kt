package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

/**
 * The floating card's shell: a rounded, translucent panel whose **outline carries
 * a slow travelling gradient** and whose fill picks up a faint bloom in the song's
 * accent colour.
 *
 * This replaces the flat `bg_popup_card` layer-list. Three reasons it had to be a
 * view rather than a drawable:
 *
 *  - the card is a window child, and a window cannot be given rounded corners by
 *    the system, so a rectangular background left four hard corners on screen;
 *  - the border should move (an aurora sweep), which needs a frame clock;
 *  - the fill should breathe with the music, and the bloom is a radial gradient
 *    that has to be recomputed as the energy changes.
 *
 * The frame loop stops when the card is detached or hidden, so an idle overlay
 * does no work.
 */
class PopupCardShell @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bloomPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density
    }
    private val path = Path()

    private var accent = 0xFF7C5CFF.toInt()
    private var energy = 0f
    private var bloom = 0f
    private var level = CardTransparency.CLEAR
    private var running = false
    private var lastFrameMs = 0L

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    init {
        setWillNotDraw(false)
    }

    /** See-through level: how much fill the panel keeps. */
    fun setCardLevel(value: Int) {
        level = CardTransparency.clamp(value)
        invalidate()
    }

    fun setAccent(color: Int) {
        if (accent == color) return
        accent = color
        startFrames()
        invalidate()
    }

    /** Live 0..1 energy; drives the bloom's strength. */
    fun setEnergy(value: Float) {
        energy = value.coerceIn(0f, 1f)
        startFrames()
    }

    private val tick = object : Runnable {
        override fun run() {
            running = false
            if (!isAttachedToWindow || visibility != VISIBLE) return
            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs).coerceIn(0L, 64L)) / 1000f
            lastFrameMs = now
            val target = energy
            val rate = if (target > bloom) 15f else 3.2f
            bloom += (target - bloom) * (1f - kotlin.math.exp(-rate * dt))
            invalidate()
            // Keep the aurora moving while the words are on screen; it is the
            // one thing that should be alive even on a quiet passage.
            startFrames()
        }
    }

    private fun startFrames() {
        if (running || !isAttachedToWindow || visibility != VISIBLE) return
        running = true
        postInvalidateOnAnimation()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastFrameMs = 0L
        startFrames()
    }

    override fun onDetachedFromWindow() {
        running = false
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            running = false
            removeCallbacks(tick)
        } else {
            startFrames()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = dp(26f)

        path.reset()
        path.addRoundRect(1f, 1f, w - 1f, h - 1f, radius, radius, Path.Direction.CW)

        // Fill: the level decides how much panel there is.
        val fillAlpha = when (level) {
            CardTransparency.GHOST -> 0
            CardTransparency.SOLID -> 235
            else -> 74
        }
        if (fillAlpha > 0) {
            fillPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(
                    withAlpha(0xFF20242C.toInt(), fillAlpha),
                    withAlpha(0xFF12151A.toInt(), fillAlpha)
                ),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(path, fillPaint)
            fillPaint.shader = null
        }

        // Bloom: a soft accent light in the upper third, swelling with the beat.
        val strength = 0.05f + 0.16f * bloom
        if (strength > 0.012f) {
            bloomPaint.shader = RadialGradient(
                w * 0.5f, h * 0.18f, w * 0.85f,
                intArrayOf(withAlpha(accent, (255 * strength).toInt()), Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(path, bloomPaint)
            bloomPaint.shader = null
        }

        // Aurora border: a gradient whose phase travels around the panel.
        val phase = (SystemClock.uptimeMillis() % 6200L) / 6200f
        val head = accent
        val tail = mixWith(accent, 0xFF7BD8FF.toInt(), 0.55f)
        val start = w * phase
        borderPaint.shader = LinearGradient(
            start, 0f, start + w, h,
            intArrayOf(
                withAlpha(head, 0xB0),
                withAlpha(tail, 0x55),
                withAlpha(0xFFFFFFFF.toInt(), 0x24),
                withAlpha(head, 0xB0)
            ),
            floatArrayOf(0f, 0.35f, 0.7f, 1f),
            Shader.TileMode.MIRROR
        )
        borderPaint.alpha = if (level == CardTransparency.GHOST) 190 else 255
        canvas.drawPath(path, borderPaint)
        borderPaint.shader = null
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)

    private fun mixWith(a: Int, b: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        fun part(x: Int, y: Int) = (x + (y - x) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or
            (part(Color.red(a), Color.red(b)) shl 16) or
            (part(Color.green(a), Color.green(b)) shl 8) or
            part(Color.blue(a), Color.blue(b))
    }
}
