package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Draws the old window above the newly themed content and cuts a liquid hole in
 * that capture. The hole reveals the new theme; everything outside it remains
 * the old captured pixels. All drawing objects and shape parameters are reused.
 */
class InkThemeWipe @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val crossfadePaint = Paint()
    private val layerBounds = RectF()

    private val edgeAngles = FloatArray(EDGE_BUMP_COUNT)
    private val edgeDistances = FloatArray(EDGE_BUMP_COUNT)
    private val edgeRadii = FloatArray(EDGE_BUMP_COUNT)
    private val dropletAngles = FloatArray(DROPLET_COUNT)
    private val dropletDistances = FloatArray(DROPLET_COUNT)
    private val dropletRadii = FloatArray(DROPLET_COUNT)

    private var capture: Bitmap? = null
    private var centerX = 0f
    private var centerY = 0f
    private var durationMs = 950L
    private var frameMs = 0f
    private var progress = 0f
    private var toLight = false
    private var fallbackColor = 0xFF000000.toInt()
    private var crossfade = false

    init {
        setWillNotDraw(false)
    }

    /**
     * Called once per tap. The random liquid parameters are generated here, not
     * during drawing, so every frame uses the same uneven shape.
     */
    fun prepare(
        capture: Bitmap?,
        centerX: Float,
        centerY: Float,
        toLight: Boolean,
        durationMs: Long,
        fallbackColor: Int,
        crossfade: Boolean = false
    ) {
        releaseCapture()
        this.capture = capture
        this.centerX = centerX
        this.centerY = centerY
        this.toLight = toLight
        this.crossfade = crossfade
        this.durationMs = if (crossfade) {
            durationMs.coerceAtLeast(1L)
        } else {
            durationMs.coerceAtLeast(BLOT_DELAY_MS + FINAL_ACCELERATION_MS + 1L)
        }
        this.fallbackColor = fallbackColor
        frameMs = 0f
        progress = 0f
        generateShape()
        invalidate()
    }

    /** Advance the single transition clock. */
    fun setFrame(elapsedMs: Float) {
        frameMs = elapsedMs.coerceIn(0f, durationMs.toFloat())
        progress = frameMs / durationMs.toFloat()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        if (crossfade) {
            drawFallback(canvas)
            return
        }
        val bitmap = capture
        if (bitmap == null || bitmap.isRecycled) {
            drawFallback(canvas)
            return
        }

        layerBounds.set(0f, 0f, width.toFloat(), height.toFloat())
        val saveCount = canvas.saveLayer(layerBounds, null)
        canvas.drawBitmap(bitmap, null, layerBounds, bitmapPaint)
        drawLiquidMask(canvas)
        canvas.restoreToCount(saveCount)
    }

    private fun drawLiquidMask(canvas: Canvas) {
        val elapsed = frameMs
        if (elapsed < BLOT_DELAY_MS) return
        val radius = radiusAt(elapsed, maxRadius())
        if (radius <= 0f) return

        // The center and overlapping bumps form one irregular cleared region.
        // CLEAR only affects this offscreen layer, revealing the new theme below.
        canvas.drawCircle(centerX, centerY, radius, maskPaint)
        for (index in 0 until EDGE_BUMP_COUNT) {
            val angle = edgeAngles[index]
            val distance = radius * edgeDistances[index]
            val bumpRadius = (radius * edgeRadii[index]).coerceAtLeast(dp(1.2f))
            canvas.drawCircle(
                centerX + cos(angle) * distance,
                centerY + sin(angle) * distance,
                bumpRadius,
                maskPaint
            )
        }

        val fly = clamp((elapsed - BLOT_DELAY_MS) / (durationMs - BLOT_DELAY_MS).toFloat())
        val swallow = clamp(
            (elapsed - (durationMs - DROPLET_SWALLOW_MS)) / DROPLET_SWALLOW_MS.toFloat()
        )
        val direction = if (toLight) -1f else 1f
        for (index in 0 until DROPLET_COUNT) {
            val angle = dropletAngles[index] + direction * fly * 0.16f
            val distance = (radius + dp(8f) + fly * dp(30f) + swallow * dp(24f)) *
                dropletDistances[index]
            val dropRadius = dp(2.8f) * dropletRadii[index] * (1f - swallow)
            if (dropRadius <= 0.1f) continue
            canvas.drawCircle(
                centerX + cos(angle) * distance,
                centerY + sin(angle) * distance,
                dropRadius,
                maskPaint
            )
        }
    }

    private fun radiusAt(elapsed: Float, maximum: Float): Float {
        val duration = durationMs.toFloat()
        val start = BLOT_DELAY_MS.toFloat()
        val growthEnd = (duration - FINAL_ACCELERATION_MS.toFloat()).coerceAtLeast(start + 1f)
        val small = dp(3f)
        val middle = maximum * 0.52f
        if (elapsed <= start) return 0f
        if (elapsed < growthEnd) {
            val amount = (elapsed - start) / (growthEnd - start)
            return lerp(small, middle, smooth(amount))
        }
        val amount = clamp((elapsed - growthEnd) / (duration - growthEnd))
        // The last fifth accelerates into the corners instead of growing linearly.
        return lerp(middle, maximum, amount * amount * amount)
    }

    private fun maxRadius(): Float {
        val x = centerX.coerceIn(0f, width.toFloat())
        val y = centerY.coerceIn(0f, height.toFloat())
        val dx = max(x, width.toFloat() - x)
        val dy = max(y, height.toFloat() - y)
        return sqrt(dx * dx + dy * dy) + dp(36f)
    }

    private fun drawFallback(canvas: Canvas) {
        crossfadePaint.color = fallbackColor
        crossfadePaint.alpha = ((1f - progress) * 255f).toInt().coerceIn(0, 255)
        val bitmap = capture
        if (bitmap != null && !bitmap.isRecycled) {
            layerBounds.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawBitmap(bitmap, null, layerBounds, crossfadePaint)
        } else {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), crossfadePaint)
        }
    }

    private fun generateShape() {
        val random = Random(System.nanoTime())
        for (index in 0 until EDGE_BUMP_COUNT) {
            edgeAngles[index] = index * (2f * PI.toFloat() / EDGE_BUMP_COUNT) +
                (random.nextFloat() - 0.5f) * 0.24f
            edgeDistances[index] = 0.76f + random.nextFloat() * 0.25f
            edgeRadii[index] = 0.18f + random.nextFloat() * 0.19f
        }
        for (index in 0 until DROPLET_COUNT) {
            dropletAngles[index] = random.nextFloat() * 2f * PI.toFloat()
            dropletDistances[index] = 0.82f + random.nextFloat() * 0.42f
            dropletRadii[index] = 0.65f + random.nextFloat() * 0.75f
        }
    }

    fun releaseCapture() {
        val old = capture
        capture = null
        if (old != null && !old.isRecycled) old.recycle()
    }

    override fun onDetachedFromWindow() {
        releaseCapture()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dp(value: Float): Float = value * density

    private fun clamp(value: Float): Float = value.coerceIn(0f, 1f)

    private fun smooth(value: Float): Float {
        val x = clamp(value)
        return x * x * (3f - 2f * x)
    }

    private fun lerp(start: Float, end: Float, amount: Float): Float =
        start + (end - start) * amount

    private companion object {
        const val BLOT_DELAY_MS = 200L
        const val FINAL_ACCELERATION_MS = 200L
        const val DROPLET_SWALLOW_MS = 250L
        const val EDGE_BUMP_COUNT = 20 // within the requested 16–24 range
        const val DROPLET_COUNT = 10 // within the requested 8–12 range
    }
}
