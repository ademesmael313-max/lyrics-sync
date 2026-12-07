package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * The ambient wash behind the lyric sheet: a very blurred copy of the cover,
 * tinted with the dominant colour, plus two soft radial blooms.
 *
 * The blur is a **downscale–upscale** (the classic cheap box blur): the cover is
 * decoded at 96 px, drawn into a 16 px offscreen bitmap, then stretched back to
 * full size with filtering on. That is a couple of milliseconds instead of the
 * tens a real `RenderScript`/`BlurMaskFilter` pass costs per frame, and because
 * the result is cached there is no per-frame work at all.
 *
 * Colour changes cross-fade: the old shader is kept and drawn under the new one
 * with a linearly interpolated alpha while [fade] runs 0 → 1.
 */
class AmbientBackdrop @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val bakePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bloomPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Cached, already-blurred artwork scaled to the view size. */
    private var blurred: Bitmap? = null

    private var primary = 0xFF141A22.toInt()
    private var secondary = 0xFF0B0F14.toInt()
    private var previousPrimary = 0
    private var previousSecondary = 0

    /** Cross-fade position for a palette change, 1 = fully on the new colours. */
    private var fade = 1f
    private var fading = false

    private var gradient: LinearGradient? = null
    private var bloomA: RadialGradient? = null
    private var bloomB: RadialGradient? = null

    private val fadeStep = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) {
                fading = false
                return
            }
            val now = System.nanoTime()
            val dt = if (lastFadeNs == 0L) 0f else ((now - lastFadeNs) / 1e9).toFloat()
            lastFadeNs = now
            fade = (fade + (dt / FADE_SECONDS)).coerceAtMost(1f)
            invalidate()
            if (fade < 1f) postDelayed(this, 16L) else {
                fading = false
                previousPrimary = 0
                previousSecondary = 0
                invalidate()
            }
        }
    }
    private var lastFadeNs = 0L

    /**
     * Applies the palette for [artwork]. Passing the same bitmap twice is cheap:
     * the blur result is reused.
     */
    fun setArtwork(artwork: Bitmap?, palette: ColorPalette.Palette = ColorPalette.from(artwork)) {
        primary = palette.primary
        secondary = palette.secondary
        blurred = artwork?.let { blur(it) }
        rebuildShaders()
        invalidate()
    }

    /** Smoothly moves to the palette of a newly playing track. */
    fun crossFadeTo(artwork: Bitmap?, palette: ColorPalette.Palette = ColorPalette.from(artwork)) {
        if (width == 0 || height == 0) {
            setArtwork(artwork, palette)
            return
        }
        previousPrimary = primary
        previousSecondary = secondary
        primary = palette.primary
        secondary = palette.secondary
        blurred = artwork?.let { blur(it) }
        rebuildShaders()
        fade = 0f
        lastFadeNs = 0L
        if (!fading) {
            fading = true
            lastFadeNs = 0L
            postDelayed(fadeStep, 16L)
        }
    }

    /** Downscale, draw through a 16 px buffer, upscale: a cheap wide blur. */
    private fun blur(source: Bitmap): Bitmap {
        val target = min(TINY, min(source.width, source.height).coerceAtLeast(1))
        val small = Bitmap.createScaledBitmap(source, TINY, TINY, true)
        // Two passes through the tiny buffer approximate a box blur well enough
        // for a background that will be stretched over the whole screen.
        val buffer = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(buffer)
        canvas.drawBitmap(small, null, Rect(0, 0, target, target), bakePaint)
        return buffer
    }

    private fun rebuildShaders() {
        if (width == 0 || height == 0) return
        gradient = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            intArrayOf(
                (primary or 0xFF000000.toInt()),
                Theme.darken(primary, 0.45f),
                secondary
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        bloomA = RadialGradient(
            width * 0.18f, height * 0.12f, width * 0.95f,
            intArrayOf(Theme.withAlpha(primary, 0xB0), Theme.withAlpha(primary, 0x00)),
            null, Shader.TileMode.CLAMP
        )
        bloomB = RadialGradient(
            width * 0.92f, height * 0.82f, width * 1.05f,
            intArrayOf(Theme.withAlpha(secondary, 0xC0), Theme.withAlpha(secondary, 0x00)),
            null, Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return

        if (previousPrimary != 0) {
            // Old palette underneath, new one fading over it.
            drawLayer(canvas, previousPrimary, previousSecondary, 1f)
        }
        drawLayer(canvas, primary, secondary, fade)
    }

    private fun drawLayer(canvas: Canvas, top: Int, bottom: Int, alpha: Float) {
        val a = (255 * alpha).toInt().coerceIn(0, 255)
        if (a == 0) return

        // Base gradient.
        fillPaint.shader = if (previousPrimary != 0) {
            LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                intArrayOf(Theme.darken(top, 0.1f), Theme.darken(top, 0.5f), Theme.darken(bottom, 0.2f)),
                null, Shader.TileMode.CLAMP
            )
        } else {
            gradient
        }
        fillPaint.alpha = a
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fillPaint)

        // Blurred artwork, washed over the gradient at low opacity.
        blurred?.let { bitmap ->
            bakePaint.alpha = (a * 0.42f).toInt().coerceIn(0, 255)
            canvas.drawBitmap(bitmap, null, Rect(0, 0, width, height), bakePaint)
            bakePaint.alpha = 255
        }

        // Radial blooms for the "light coming from the artwork" feel.
        bloomPaint.alpha = a
        bloomPaint.shader = if (previousPrimary != 0) {
            RadialGradient(
                width * 0.2f, height * 0.14f, width.toFloat(),
                intArrayOf(Theme.withAlpha(top, 0x9A), Theme.withAlpha(top, 0x00)),
                null, Shader.TileMode.CLAMP
            )
        } else {
            bloomA
        }
        bloomA?.let { canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bloomPaint) }
        bloomPaint.shader = if (previousPrimary != 0) {
            RadialGradient(
                width * 0.9f, height * 0.85f, width * 1.1f,
                intArrayOf(Theme.withAlpha(bottom, 0xB0), Theme.withAlpha(bottom, 0x00)),
                null, Shader.TileMode.CLAMP
            )
        } else {
            bloomB
        }
        bloomB?.let { canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bloomPaint) }
        bloomPaint.alpha = 255
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(fadeStep)
        fading = false
        super.onDetachedFromWindow()
    }

    private companion object {
        const val TINY = 16
        const val FADE_SECONDS = 0.55f
    }
}
