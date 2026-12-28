package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

/**
 * The card's live indicator: a filled dot with a halo that pulses on the beat.
 *
 * It replaces the static ring in the header. A dot that breathes is the cheapest
 * honest signal that the overlay is following the song rather than frozen on a
 * still frame — and when the track is paused it stops pulsing and dims, so
 * "playing" and "paused" are readable at a glance without a word of text.
 */
class PulseDot @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
    private var accent = 0xFF7C5CFF.toInt()
    private var energy = 0f
    private var playing = true
    private var running = false
    private var lastFrameMs = 0L

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    fun setAccent(color: Int) {
        if (accent == color) return
        accent = color
        invalidate()
    }

    fun setEnergy(value: Float) {
        energy = value.coerceIn(0f, 1f)
        ensureFrames()
    }

    fun setPlaying(value: Boolean) {
        if (playing == value) return
        playing = value
        ensureFrames()
        invalidate()
    }

    private val tick = object : Runnable {
        override fun run() {
            running = false
            if (!canDraw()) return
            invalidate()
            ensureFrames()
        }
    }

    private fun canDraw(): Boolean =
        isAttachedToWindow && isShown && visibility == VISIBLE &&
            powerManager?.isInteractive != false && animationsEnabled()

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

    private fun ensureFrames() {
        // Only animate while the dot can actually be seen moving.
        if (!playing || !canDraw() || running) return
        running = true
        postInvalidateOnAnimation()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureFrames()
    }

    override fun onDetachedFromWindow() {
        running = false
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f

        // Beat: a sine whose period tightens as the energy rises (1.1 s → 0.5 s).
        val phase = if (playing) {
            val period = 1100f - 600f * energy
            val t = (SystemClock.uptimeMillis() % period.toLong()) / period
            kotlin.math.sin(t * Math.PI).toFloat()
        } else 0f

        val haloRadius = radius * (0.72f + 0.5f * phase)
        haloPaint.shader = RadialGradient(
            cx, cy, haloRadius,
            intArrayOf(withAlpha(accent, (70 + 90 * phase).toInt()), 0x00000000),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, haloRadius, haloPaint)
        haloPaint.shader = null

        corePaint.color = if (playing) accent else withAlpha(accent, 90)
        corePaint.alpha = if (playing) 255 else 150
        canvas.drawCircle(cx, cy, radius * (0.34f + 0.06f * phase), corePaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)
}
