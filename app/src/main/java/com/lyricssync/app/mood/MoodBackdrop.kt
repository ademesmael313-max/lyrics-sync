package com.lyricssync.app.mood

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * The "living" UI layer: a background that breathes.
 *
 * Three stacked painters, in draw order:
 *  1. a vertical gradient in the mood's colours, cross-faded when the mood changes;
 *  2. two radial blooms that swell and contract on a sine of the mood's
 *     [Mood.breathSeconds] — 7 s per breath for melancholy, 1.5 s for energy — with
 *     the swell amount driven by the engine's live energy, so a drop visibly hits;
 *  3. particles: slow drifting snow for melancholy and calm, fast rising sparks for
 *     energy, near-still dust for neutral.
 *
 * Frame cost is bounded: particles are a fixed pool ([PARTICLES]), positions are
 * time-integrated from a single elapsed value instead of being stepped per frame,
 * and the whole loop stops when the view is detached or the mood is at rest.
 */
class MoodBackdrop @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bloom = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spark = Paint(Paint.ANTI_ALIAS_FLAG)

    private var mood = Mood.NEUTRAL
    private var previousMood = Mood.NEUTRAL

    /** Cross-fade between the two moods, 1 = entirely the new one. */
    private var blend = 1f
    private var blending = false

    /** Live 0..1 energy from the engine; nudges the bloom and the drift speed. */
    private var energy = 0.35f

    /** Accent chosen from the album art, mixed into the mood's glow. */
    private var accent = 0

    private var frame = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            invalidate()
            postOnAnimation(this)
        }
    }
    private var running = false

    private val random = Random(7)
    private val xs = FloatArray(PARTICLES)
    private val ys = FloatArray(PARTICLES)
    private val speeds = FloatArray(PARTICLES)
    private val sizes = FloatArray(PARTICLES)
    private val phases = FloatArray(PARTICLES)

    init {
        for (i in 0 until PARTICLES) {
            xs[i] = random.nextFloat()
            ys[i] = random.nextFloat()
            speeds[i] = 0.4f + random.nextFloat() * 0.9f
            sizes[i] = 0.9f + random.nextFloat() * 2.3f
            phases[i] = random.nextFloat() * 6.28f
        }
        spark.style = Paint.Style.FILL
    }

    /** Sets the album accent so the mood glow belongs to this record, not a preset. */
    fun setAccent(color: Int) {
        accent = color
        invalidate()
    }

    /** Switches mood with a cross-fade; the same mood twice is a no-op. */
    fun setMood(next: Mood, immediate: Boolean = false) {
        if (next == mood && !immediate) return
        previousMood = mood
        mood = next
        if (immediate || width == 0) {
            blend = 1f
            blending = false
        } else {
            blend = 0f
            blending = true
            start()
        }
        invalidate()
    }

    /** Live energy, 0..1: moves the bloom's amplitude without changing the mood. */
    fun setEnergy(value: Float) {
        energy = value.coerceIn(0f, 1f)
    }

    private fun start() {
        if (running || !isAttachedToWindow) return
        running = true
        postOnAnimation(frame)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        start()
    }

    override fun onDetachedFromWindow() {
        running = false
        removeCallbacks(frame)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) start() else {
            running = false
            removeCallbacks(frame)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        // Re-arm: onDraw is the one place that knows the view is actually on screen.
        if (!running && isAttachedToWindow && visibility == VISIBLE) start()

        if (blending) blend = (blend + MIX_STEP).coerceAtMost(1f)
        if (blending && blend >= 1f) blending = false

        if (blend < 1f) painter(canvas, previousMood, w, h, 1f - blend)
        painter(canvas, mood, w, h, blend)

        fireflies(canvas, w, h, mood, blend)
        if (blending) invalidate()
    }

    /** One mood's gradient + breathing blooms at [alpha]. */
    private fun painter(canvas: Canvas, m: Mood, w: Float, h: Float, alpha: Float) {
        if (alpha <= 0.01f) return
        val a = (255 * alpha).toInt().coerceIn(0, 255)

        fill.shader = LinearGradient(
            0f, 0f, w * 0.35f, h,
            intArrayOf(m.top, m.bottom),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        fill.alpha = a
        canvas.drawRect(0f, 0f, w, h, fill)

        // Breathing: one slow sine, offset copy for the second bloom.
        val seconds = (SystemClock.elapsedRealtime() % 600_000L) / 1000f
        val rate = 6.2832f / m.breathSeconds
        val breath = (0.5f + 0.5f * sin(seconds * rate)).coerceIn(0f, 1f)
        // Energy floods the glow: a loud section is visibly brighter.
        val swell = (0.55f + 0.45f * breath) * (0.7f + 0.6f * energy)
        val shift = 0.06f * sin(seconds * rate * 0.5f)

        val base = if (accent != 0) mixColor(m.glow, accent, 0.35f) else m.glow
        bloom.shader = RadialGradient(
            w * (0.5f + shift), h * (0.34f - shift * 0.5f),
            w * (0.62f + 0.16f * swell),
            intArrayOf(withAlpha(base, (0.42f * swell * alpha * 255).toInt()), withAlpha(base, 0)),
            null, Shader.TileMode.CLAMP
        )
        bloom.alpha = 255
        canvas.drawRect(0f, 0f, w, h, bloom)

        bloom.shader = RadialGradient(
            w * (0.18f - shift), h * 0.18f,
            w * 0.55f,
            intArrayOf(withAlpha(m.glowAlt, (0.30f * swell * alpha * 255).toInt()), withAlpha(m.glowAlt, 0)),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, bloom)
    }

    /** Particles: one pass, additive, positions derived from elapsed time. */
    private fun fireflies(canvas: Canvas, w: Float, h: Float, m: Mood, alpha: Float) {
        if (alpha <= 0.05f) return
        val count = when (m.particle) {
            Particle.SPARKS -> PARTICLES
            Particle.SNOW -> (PARTICLES * 0.8f).toInt()
            Particle.DUST -> (PARTICLES * 0.45f).toInt()
        }
        val seconds = (SystemClock.elapsedRealtime() / 1000f)
        // Energy speeds the drift up; melancholy is slow by design.
        val speedScale = when (m.particle) {
            Particle.SPARKS -> 0.10f + 0.16f * energy
            Particle.SNOW -> 0.012f
            Particle.DUST -> 0.004f
        }
        spark.color = withAlpha(m.badge, 255)
        for (i in 0 until count) {
            val drift = (speeds[i] * speedScale * seconds) % 1f
            val y: Float
            val x: Float
            if (m.particle == Particle.SPARKS) {
                // Sparks rise and fade near the top.
                y = h * (1f - drift)
                x = xs[i] * w + sin(seconds * speeds[i] * 1.7f + phases[i]) * w * 0.02f
            } else {
                // Snow / dust falls, with a slow sideways sway.
                y = h * drift
                x = (xs[i] * w + sin(seconds * 0.6f * speeds[i] + phases[i]) * w * 0.035f + w) % w
            }
            val life = if (m.particle == Particle.SPARKS) (1f - abs(drift - 0.5f) * 2f) else 1f
            val size = sizes[i] * if (m.particle == Particle.SPARKS) 1.4f else 1f
            spark.alpha = ((if (m.particle == Particle.SPARKS) 0.75f else 0.4f) * life * alpha * 255)
                .toInt().coerceIn(0, 255)
            canvas.drawCircle(x, y, size, spark)
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)

    private fun mixColor(a: Int, b: Int, ratio: Float): Int {
        val r = (Color.red(a) * (1 - ratio) + Color.red(b) * ratio).toInt()
        val g = (Color.green(a) * (1 - ratio) + Color.green(b) * ratio).toInt()
        val bl = (Color.blue(a) * (1 - ratio) + Color.blue(b) * ratio).toInt()
        return Color.rgb(r, g, bl)
    }

    private companion object {
        const val PARTICLES = 90
        /** Blend step per frame: about a third of a second at 60 fps. */
        val MIX_STEP = 0.16f
    }
}

/** A small "Mood detected" badge: dot, label and a one-line hint, in the mood colour. */
class MoodBadge(context: Context) : android.widget.LinearLayout(context) {

    private val dot = android.widget.TextView(context).apply {
        text = "●"
        textSize = 11f
    }
    private val title = android.widget.TextView(context).apply {
        textSize = 11f
        letterSpacing = 0.06f
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    init {
        orientation = HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(5), dp(12), dp(5))
        addView(dot)
        addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        background = com.lyricssync.app.ui.Theme.rounded(0x33FFFFFF, dp(999).toFloat(), 0x22FFFFFF)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun bind(mood: Mood, live: Boolean, energy: Float) {
        val colour = mood.badge
        dot.setTextColor(colour)
        title.text = if (live) "Mood detected · ${mood.label}" else "Mood · ${mood.label}"
        title.setTextColor(colour)
        // The badge itself brightens with the energy, like the glow behind it.
        alpha = 0.65f + 0.35f * energy.coerceIn(0f, 1f)
    }
}
