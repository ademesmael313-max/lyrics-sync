package com.lyricssync.app.ui

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageView
import com.lyricssync.app.R

/**
 * See-through floating lyrics.
 *
 * The card keeps its shape and its border, but the **fill** fades away while the
 * words stay at full contrast. A plain translucent background would let a bright
 * page bleed through and make the lyric unreadable, so the fade is paired with a
 * scrim drawn *behind the text only* ([CardScrim]): a soft dark plate that tracks
 * the lyric block and feathers out at its edges. Readability is preserved while the
 * panel itself disappears.
 *
 * Three levels:
 *  - [SOLID]  the original frosted glass;
 *  - [CLEAR]  the fill drops to a whisper, text stays solid (the default);
 *  - [GHOST]  no fill at all, hairline outline, slightly stronger scrim.
 */
object CardTransparency {

    const val SOLID = 0
    const val CLEAR = 1
    const val GHOST = 2

    val LABELS = listOf("Solid", "Clear", "Ghost")

    fun clamp(level: Int): Int = level.coerceIn(SOLID, GHOST)

    /** Fill alpha per level, 0..255. */
    fun fillAlpha(level: Int): Int = when (clamp(level)) {
        GHOST -> 0
        SOLID -> 255
        else -> 46
    }

    /** Background scrim alpha per level, drawn only behind the lyric text. */
    fun scrimAlpha(level: Int): Int = when (clamp(level)) {
        GHOST -> 152
        SOLID -> 120
        else -> 104
    }

    /** Alpha of the dimmed lines (past / next) per level. */
    fun pastAlpha(level: Int): Int = if (clamp(level) == GHOST) 0x47 else 0x33
    fun nextAlpha(level: Int): Int = if (clamp(level) == GHOST) 0x7A else 0x66

    fun label(level: Int): String = LABELS[clamp(level)]

    /**
     * Applies [level] to the card and its lyric view. Two properties and a few
     * ints, so it is safe to call straight from a menu tap.
     */
    fun apply(card: View, lines: PopupLyricsView, level: Int, shell: View? = null) {
        // The rounded panel is the shell now: the card itself stays transparent and
        // the shell owns the fill, the border and the corner radius. Creating a
        // CardSurface here would paint a square glass panel over the shell.
        if (shell != null) {
            (shell as? PopupCardShell)?.setCardLevel(level)
        } else {
            val corner = 24f * card.resources.displayMetrics.density
            val surface = card.background as? CardSurface
            if (surface == null) card.background = CardSurface(level, corner)
            else surface.setCardLevel(level)
        }
        lines.setTransparency(level)
        // The header hairline belongs to the glass; on ghost it is a stray line.
        card.findViewById<View>(R.id.popupDivider)?.alpha = if (clamp(level) == GHOST) 0.3f else 1f
    }

    /** Icon buttons stay legible when the panel around them is gone. */
    fun tintActions(root: View, color: Int) {
        val tint = ColorStateList.valueOf(color)
        listOf(R.id.popupMore, R.id.popupTextOptions, R.id.popupClose, R.id.popupAdd, R.id.popupResize)
            .mapNotNull { runCatching { root.findViewById<View>(it) }.getOrNull() }
            .forEach { view ->
                if (view is ImageView) view.imageTintList = tint
            }
    }
}

/**
 * The card's background as a drawable, so the fade is one `setLevel` instead of a
 * rebuilt `layer-list`. Structure: translucent fill, then a 1 dp border. On
 * [CardTransparency.GHOST] the fill is skipped and the border thins, which is what
 * makes the text look like it is floating straight on the page.
 */
class CardSurface(level: Int, private val cornerRadius: Float) : Drawable() {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var current = CardTransparency.clamp(level)

    /** Applies a new transparency level (names it [setCardLevel] to avoid the Drawable `level` API). */
    fun setCardLevel(level: Int) {
        current = CardTransparency.clamp(level)
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val left = bounds.left.toFloat()
        val top = bounds.top.toFloat()
        val right = bounds.right.toFloat()
        val bottom = bounds.bottom.toFloat()
        val fillAlpha = CardTransparency.fillAlpha(current)
        if (fillAlpha > 0) {
            fill.color = 0xE6404652.toInt()
            fill.alpha = fillAlpha
            canvas.drawRoundRect(left, top, right, bottom, cornerRadius, cornerRadius, fill)
        }
        val ghost = current == CardTransparency.GHOST
        border.strokeWidth = if (ghost) 1f * (cornerRadius / 24f) else 1f * (cornerRadius / 24f)
        border.color = if (ghost) 0x2EFFFFFF else 0x3DFFFFFF
        val inset = border.strokeWidth / 2f
        canvas.drawRoundRect(
            left + inset, top + inset, right - inset, bottom - inset,
            cornerRadius, cornerRadius, border
        )
    }

    override fun setAlpha(alpha: Int) {
        fill.alpha = CardTransparency.fillAlpha(current) * alpha / 255
        border.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fill.colorFilter = colorFilter
        border.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("The surface is translucent glass")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * A soft dark plate behind the lyric stack, drawn by [PopupLyricsView] *under* its
 * words so the text keeps its contrast once the card's fill is gone.
 *
 * Two layers: a vertical gradient that fades to nothing at the top and bottom — no
 * hard rectangle edge over whatever the user has on screen — and a radial pull that
 * centres the darkening on the text block rather than the card.
 */
class CardScrim : Drawable() {

    private val plate = Paint(Paint.ANTI_ALIAS_FLAG)
    private val radial = Paint(Paint.ANTI_ALIAS_FLAG)
    private var alpha = 104
    private var centreFraction = 0.5f
    private var plateShader: LinearGradient? = null
    private var radialShader: RadialGradient? = null
    private var plateTop = 0f
    private var plateBottom = 0f

    fun setCentre(fraction: Float) {
        val next = fraction.coerceIn(0f, 1f)
        if (centreFraction == next) return
        centreFraction = next
        rebuildShaders()
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rebuildShaders()
    }

    /** Gradients are expensive to create, so only geometry/style changes rebuild them. */
    private fun rebuildShaders() {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f || alpha <= 0) {
            plateShader = null
            radialShader = null
            return
        }
        plateTop = bounds.top + h * (centreFraction - 0.46f).coerceIn(0f, 0.54f)
        plateBottom = (plateTop + h * 0.92f).coerceAtMost(bounds.bottom.toFloat())
        val solid = (alpha shl 24) or 0x000000
        plateShader = LinearGradient(
            bounds.left.toFloat(), plateTop, bounds.left.toFloat(), plateBottom,
            intArrayOf(Color.TRANSPARENT, solid, solid, Color.TRANSPARENT),
            floatArrayOf(0f, 0.24f, 0.76f, 1f),
            Shader.TileMode.CLAMP
        )
        radialShader = RadialGradient(
            bounds.left + w / 2f, bounds.top + h * centreFraction, w * 0.8f,
            intArrayOf(solid, Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        if (alpha <= 0) return
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        plate.shader = plateShader
        radial.shader = radialShader
        canvas.drawRect(bounds.left.toFloat(), plateTop, bounds.right.toFloat(), plateBottom, plate)
        canvas.drawRect(
            bounds.left.toFloat(), bounds.top.toFloat(),
            bounds.right.toFloat(), bounds.bottom.toFloat(), radial
        )
    }

    fun setScrimAlpha(value: Int) {
        val next = value.coerceIn(0, 255)
        if (alpha == next) return
        alpha = next
        rebuildShaders()
        invalidateSelf()
    }

    override fun setAlpha(a: Int) {
        val next = a.coerceIn(0, 255)
        if (alpha == next) return
        alpha = next
        rebuildShaders()
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("The scrim is always translucent")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
