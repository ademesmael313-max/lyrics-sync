package com.lyricssync.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

/**
 * The live curve above the band sliders: one smooth line through the ten gains,
 * filled down to the 0 dB line.
 *
 * Two things make it feel alive rather than a static graph:
 *
 *  - **It follows the sliders.** Whatever the towers are showing is what the line
 *    draws, so a preset sweep, a drag or the opening rise all animate the curve.
 *  - **It takes its colour from its own shape.** A bass-heavy curve runs warm
 *    (amber → rose), a treble-heavy one runs cool (teal → violet). The gradient is
 *    interpolated, not switched, so the colour drifts as you drag instead of
 *    snapping at a threshold.
 *
 * A travelling highlight dot sits on the loudest band so the eye has somewhere to
 * land; it eases to its new home whenever the curve changes.
 */
class EqCurveView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** Ten gains in dB, matching [com.lyricssync.app.player.EqEngine.BANDS]. */
    private var gains: FloatArray = FloatArray(10)

    /** Normalised 0..1 slider positions driving the drawing values. */
    private var shown: FloatArray = FloatArray(10)

    var minDb = -12f
        set(value) { field = value; invalidate() }

    var maxDb = 12f
        set(value) { field = value; invalidate() }

    var accentColor: Int = 0xFFFF5C8A.toInt()
        set(value) { field = value; invalidate() }

    var lineColor: Int = 0xFFFFFFFF.toInt()
        set(value) { field = value; invalidate() }

    var gridColor: Int = 0x22FFFFFF
        set(value) { field = value; invalidate() }

    var onLevelHint: ((Int) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(0.8f)
    }

    private val fillPath = Path()
    private val linePath = Path()

    /** Where the travelling dot is right now, in band-index units. */
    private var dotX = 0f
    private var dotAnimator: ValueAnimator? = null

    /** 0..1 wobble used by the halo so the dot is never perfectly still. */
    private var pulse = 0f
    private var pulseAnimator: ValueAnimator? = null

    /** Warm→cool blend, eased so colour changes read as a drift, not a cut. */
    private var warmth = 0.5f
    private var warmthAnimator: ValueAnimator? = null

    init {
        isClickable = false
        // The curve is decorative for accessibility; the sliders carry the values.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Sets the target curve; the drawn line follows over [durationMs]. */
    fun setGains(values: FloatArray, animate: Boolean = true, durationMs: Long = 420L) {
        gains = FloatArray(values.size) { values.getOrElse(it) { 0f } }
        animateWarmth()
        if (!animate) {
            shown = gains.copyOf()
            dotX = hottestBand().toFloat()
            invalidate()
            return
        }
        val from = shown.copyOf()
        val to = gains.copyOf()
        if (from.size != to.size) {
            shown = to
            invalidate()
            return
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = durationMs
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { animator ->
                val t = animator.animatedValue as Float
                for (index in to.indices) {
                    shown[index] = from[index] + (to[index] - from[index]) * t
                }
                invalidate()
            }
            start()
        }
        moveDotTo(hottestBand(), durationMs)
    }

    /**
     * Follows a drag without easing: while a finger is on a tower the line has to
     * track it exactly, or the graph lags the sound.
     */
    fun snapTo(values: FloatArray) {
        gains = FloatArray(values.size) { values.getOrElse(it) { 0f } }
        shown = gains.copyOf()
        animateWarmth()
        moveDotTo(hottestBand(), 140L)
        invalidate()
    }

    /** The band with the most gain — where the travelling dot parks. */
    private fun hottestBand(): Int {
        var best = 0
        var bestAbs = -1f
        shown.forEachIndexed { index, value ->
            if (abs(value) > bestAbs) {
                bestAbs = abs(value)
                best = index
            }
        }
        return best
    }

    private fun moveDotTo(index: Int, durationMs: Long) {
        dotAnimator?.cancel()
        dotAnimator = ValueAnimator.ofFloat(dotX, index.toFloat()).apply {
            this.duration = durationMs
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                dotX = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /**
     * Warm when the low bands carry the curve, cool when the high ones do. The
     * weight is a gain-weighted centroid over the ten bands, so a huge bass boost
     * with a small treble cut still reads as warm.
     */
    private fun animateWarmth() {
        var weighted = 0f
        var total = 0f
        gains.forEachIndexed { index, db ->
            weighted += index * abs(db)
            total += abs(db)
        }
        // Flat (nothing boosted) sits at neutral 0.5 rather than jumping around.
        val target = if (total < 0.5f) 0.5f else (weighted / total) / (gains.size - 1)
        warmthAnimator?.cancel()
        warmthAnimator = ValueAnimator.ofFloat(warmth, target.coerceIn(0f, 1f)).apply {
            duration = 380L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                warmth = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** Two-stop palette derived from [warmth] plus the theme accent. */
    private fun palette(): Pair<Int, Int> {
        val warmStart = 0xFFFFB347.toInt() // amber
        val warmEnd = 0xFFFF5C8A.toInt() // rose
        val coolStart = 0xFF3DDCC4.toInt() // teal
        val coolEnd = 0xFF7C5CFF.toInt() // violet
        val start = lerpColor(warmStart, coolStart, warmth)
        val end = lerpColor(warmEnd, coolEnd, warmth)
        // Pull both stops a little towards the theme accent so the curve belongs
        // to the app's palette rather than being a fixed rainbow.
        return lerpColor(start, accentColor, 0.25f) to lerpColor(end, accentColor, 0.12f)
    }

    private fun lerpColor(from: Int, to: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * f).toInt(),
            (Color.red(from) + (Color.red(to) - Color.red(from)) * f).toInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * f).toInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f).toInt()
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startPulse()
    }

    override fun onDetachedFromWindow() {
        pulseAnimator?.cancel()
        dotAnimator?.cancel()
        warmthAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    /** A slow breath on the halo, so the graph is never dead still. */
    private fun startPulse() {
        if (pulseAnimator?.isRunning == true) return
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1_900L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener {
                pulse = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun xFor(index: Float): Float {
        val count = (shown.size - 1).coerceAtLeast(1)
        return dp(10f) + index / count * (width - dp(20f))
    }

    private fun yFor(db: Float): Float {
        val fraction = ((db - minDb) / (maxDb - minDb)).coerceIn(0f, 1f)
        val top = dp(10f)
        val bottom = height - dp(10f)
        return bottom - fraction * (bottom - top)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0 || shown.isEmpty()) return

        // Grid: the 0 dB line plus a faint pair, so the curve has a floor to sit on.
        gridPaint.color = gridColor
        listOf(-6f, 0f, 6f).forEach { db ->
            val y = yFor(db)
            canvas.drawLine(dp(10f), y, width - dp(10f), y, gridPaint)
        }

        // Build the curve as a Catmull-Rom spline through the band values; a
        // straight polyline looks like a chart, a spline looks like a response.
        linePath.reset()
        val points = ArrayList<Pair<Float, Float>>(shown.size)
        shown.forEachIndexed { index, db -> points.add(xFor(index.toFloat()) to yFor(db)) }

        linePath.moveTo(points[0].first, points[0].second)
        for (index in 0 until points.size - 1) {
            val p0 = points[(index - 1).coerceAtLeast(0)]
            val p1 = points[index]
            val p2 = points[index + 1]
            val p3 = points[(index + 2).coerceAtMost(points.size - 1)]
            val c1x = p1.first + (p2.first - p0.first) / 6f
            val c1y = p1.second + (p2.second - p0.second) / 6f
            val c2x = p2.first - (p3.first - p1.first) / 6f
            val c2y = p2.second - (p3.second - p1.second) / 6f
            linePath.cubicTo(c1x, c1y, c2x, c2y, p2.first, p2.second)
        }

        val (start, end) = palette()
        val zeroY = yFor(0f)

        // Fill down to the 0 dB line: above it for boost, below it for cut.
        fillPath.set(linePath)
        fillPath.lineTo(points.last().first, zeroY)
        fillPath.lineTo(points.first().first, zeroY)
        fillPath.close()
        fillPaint.shader = LinearGradient(
            dp(10f), 0f, width - dp(10f), 0f,
            Theme.withAlpha(start, 0x4A),
            Theme.withAlpha(end, 0x4A),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(fillPath, fillPaint)
        fillPaint.shader = null

        linePaint.shader = LinearGradient(
            dp(10f), 0f, width - dp(10f), 0f,
            start, end, Shader.TileMode.CLAMP
        )
        canvas.drawPath(linePath, linePaint)
        linePaint.shader = null

        // Travelling dot on the loudest band, with a breathing halo.
        val band = dotX.coerceIn(0f, (shown.size - 1).toFloat())
        val lower = band.toInt().coerceAtMost(shown.size - 1)
        val upper = (lower + 1).coerceAtMost(shown.size - 1)
        val mix = band - lower
        val db = shown[lower] + (shown[upper] - shown[lower]) * mix
        val dx = xFor(band)
        val dy = yFor(db)
        val haloRadius = dp(7f) + dp(3.5f) * pulse

        haloPaint.color = Theme.withAlpha(start, 0x30)
        canvas.drawCircle(dx, dy, haloRadius, haloPaint)
        dotPaint.color = lineColor
        canvas.drawCircle(dx, dy, dp(3.2f), dotPaint)

        // A second, smaller dot at the far end keeps the line from ending in air.
        val trailing = points.last()
        dotPaint.color = Theme.withAlpha(lineColor, 0x88)
        canvas.drawCircle(trailing.first, trailing.second, dp(2.2f), dotPaint)
    }
}
