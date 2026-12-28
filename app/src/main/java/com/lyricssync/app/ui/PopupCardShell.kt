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
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager

    private var accent = 0xFF7C5CFF.toInt()
    private var energy = 0f
    private var bloom = 0f
    private var level = CardTransparency.CLEAR
    private var style: CardStyle.Style = CardStyle.STYLES.first()
    private var cornerRadiusPx: Float? = null
    private var running = false
    private var lastFrameMs = 0L

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    init {
        setWillNotDraw(false)
    }

    /**
     * See-through level: how much fill the panel keeps.
     *
     * Still honoured *on top of* the style, because it is a modifier people have been
     * using for a while: a Ghost with the level set to Solid is a solid Ghost, which is
     * a perfectly reasonable thing to want.
     */
    fun setCardLevel(value: Int) {
        level = CardTransparency.clamp(value)
        invalidate()
    }

    /** Applies a card style. All of the look comes from here. */
    fun setStyle(value: CardStyle.Style) {
        if (style == value) return
        style = value
        // A style with no animation does not need the frame loop; stop it so an idle
        // letterbox card costs nothing.
        if (value.border != CardStyle.Border.AURORA) {
            running = false
            removeCallbacks(tick)
        } else {
            startFrames()
        }
        invalidate()
    }

    fun setAccent(color: Int) {
        if (accent == color) return
        accent = color
        startFrames()
        invalidate()
    }

    /** Radius supplied by the island while its one shape changes size. */
    fun setCornerRadius(radiusPx: Float) {
        val next = radiusPx.coerceAtLeast(0f)
        if (cornerRadiusPx == next) return
        cornerRadiusPx = next
        invalidate()
    }

    /** Live 0..1 energy; drives the bloom's strength. */
    fun setEnergy(value: Float) {
        energy = value.coerceIn(0f, 1f)
        // Non-aurora styles are static; redraw a changed bloom without starting
        // a permanent frame loop.
        if (style.border != CardStyle.Border.AURORA) {
            bloom = energy
            invalidate()
        }
        startFrames()
    }

    private val tick = object : Runnable {
        override fun run() {
            running = false
            if (!canDraw()) return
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

    private fun canDraw(): Boolean =
        isAttachedToWindow && isShown && visibility == VISIBLE &&
            powerManager?.isInteractive != false

    private fun startFrames() {
        if (running || style.border != CardStyle.Border.AURORA ||
            !canDraw() || !animationsEnabled()
        ) return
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
        // Letterbox is the one style that is not a rounded card: a subtitle bar runs
        // edge to edge, so its radius is a fraction of the height rather than a pill.
        // The island can override this while its single shape morphs.
        val radius = cornerRadiusPx ?: if (style.key == "LETTERBOX") dp(14f) else dp(26f)

        path.reset()
        path.addRoundRect(1f, 1f, w - 1f, h - 1f, radius, radius, Path.Direction.CW)

        // Fill: the style decides how much panel there is; the transparency level can
        // push it down further (never up, so a style stays recognisable).
        val styleAlpha = style.fillAlpha
        val levelAlpha = when (level) {
            CardTransparency.GHOST -> 0
            CardTransparency.SOLID -> 235
            else -> 74
        }
        // min(): the level can make a style lighter, never heavier. max() would let
        // "Solid" turn a Ghost into a glass panel, which is not what either name means.
        val fillAlpha = if (styleAlpha == 0) 0 else minOf(styleAlpha, levelAlpha)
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

        // Bloom: a soft accent light in the upper third, swelling with the beat. The
        // styles that are "nothing but words" do not get one: it would be a panel.
        val strength = 0.05f + 0.16f * bloom
        if (strength > 0.012f && style.fillAlpha > 0) {
            bloomPaint.shader = RadialGradient(
                w * 0.5f, h * 0.18f, w * 0.85f,
                intArrayOf(withAlpha(accent, (255 * strength).toInt()), Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(path, bloomPaint)
            bloomPaint.shader = null
        }

        when (style.border) {
            CardStyle.Border.NONE -> Unit
            CardStyle.Border.HAIRLINE -> {
                borderPaint.strokeWidth = dp(CardStyle.strokeDp(style.border))
                borderPaint.alpha = 0x66
                borderPaint.shader = null
                borderPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawPath(path, borderPaint)
            }
            CardStyle.Border.FRAME -> {
                borderPaint.strokeWidth = dp(CardStyle.strokeDp(style.border))
                borderPaint.alpha = 0xFF
                borderPaint.shader = null
                borderPaint.color = withAlpha(accent, 0xCC)
                canvas.drawPath(path, borderPaint)
            }
            CardStyle.Border.AURORA -> {
                borderPaint.strokeWidth = dp(CardStyle.strokeDp(style.border))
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
        }
        // Aurora is the only style that needs a clock, and the tick keeps it moving.
        if (style.border == CardStyle.Border.AURORA) startFrames()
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
