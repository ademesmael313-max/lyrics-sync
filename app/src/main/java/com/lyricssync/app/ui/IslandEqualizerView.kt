package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.os.PowerManager
import android.provider.Settings

/** A tiny, framework-only equalizer for the pill shape. */
class IslandEqualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val density = resources.displayMetrics.density
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private var energy = 0.2f
    private var playing = true
    private var accent = 0xFF7C5CFF.toInt()
    private var phase = 0f
    private var running = false
    private var lastFrameMs = 0L

    private fun dp(value: Float) = value * density

    fun setAccent(color: Int) {
        if (accent == color) return
        accent = color
        barPaint.color = color
        invalidate()
    }

    fun setEnergy(value: Float) {
        energy = value.coerceIn(0f, 1f)
        invalidate()
        ensureFrames()
    }

    fun setPlaying(value: Boolean) {
        if (playing == value) return
        playing = value
        if (!value) stopFrames()
        invalidate()
        ensureFrames()
    }

    private val tick = object : Runnable {
        override fun run() {
            running = false
            if (!canDraw()) return
            val now = android.os.SystemClock.uptimeMillis()
            val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs).coerceIn(0L, 64L)) / 1000f
            lastFrameMs = now
            phase += dt * (2.2f + energy * 5.5f)
            invalidate()
            ensureFrames()
        }
    }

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

    private fun canDraw(): Boolean =
        isAttachedToWindow && isShown && visibility == VISIBLE &&
            powerManager?.isInteractive != false && animationsEnabled()

    private fun ensureFrames() {
        if (running || !playing || !canDraw()) return
        running = true
        postOnAnimation(tick)
    }

    private fun stopFrames() {
        running = false
        lastFrameMs = 0L
        removeCallbacks(tick)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        barPaint.color = accent
        val count = 4
        val gap = dp(3f)
        val barWidth = ((width - gap * (count - 1)) / count).coerceAtLeast(1f)
        val center = height * 0.5f
        for (index in 0 until count) {
            val wave = if (playing && animationsEnabled()) {
                kotlin.math.sin(phase + index * 1.35f) * 0.5f + 0.5f
            } else 0.35f + index * 0.08f
            val amplitude = dp(5f) + dp(13f) * energy
            val barHeight = (dp(5f) + amplitude * wave).coerceIn(dp(4f), height * 0.82f)
            val left = index * (barWidth + gap)
            barPaint.alpha = (150 + 105 * wave).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(
                left, center - barHeight / 2f, left + barWidth, center + barHeight / 2f,
                barWidth / 2f, barWidth / 2f, barPaint
            )
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureFrames()
    }

    override fun onDetachedFromWindow() {
        stopFrames()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) ensureFrames() else stopFrames()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) ensureFrames() else stopFrames()
    }
}
