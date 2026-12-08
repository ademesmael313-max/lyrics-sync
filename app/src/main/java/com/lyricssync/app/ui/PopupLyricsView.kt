package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.lyricssync.app.lrc.LyricLine
import kotlin.math.abs
import kotlin.math.exp

/**
 * Musixmatch-style three-line lyric for the floating card.
 *
 * The card shows a **window** on the song rather than one line: the line just
 * sung fades to 20 %, the current line is crisp white at full size, and the next
 * line is a 40 % teaser. On a line change the three slots roll upward — the new
 * current line rises into the middle as the old one fades out — and the current
 * line gets a short spring settle so the change reads as motion, not a swap.
 *
 * All of it is time-integrated (no fixed per-frame step), and the frame loop
 * stops the moment the roll has settled and no spring is moving.
 */
class PopupLyricsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -1

    /** Roll progress 0 → 1 for the current line change. */
    private var roll = 1f
    private var rollVelocity = 0f
    private var rolling = false

    /** Spring settle for the current line's emphasis. */
    private var emphasis = 1f
    private var emphasisVelocity = 0f

    private var lastFrameMs = 0L
    private var running = false

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val currentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
        color = 0xFFFFFFFF.toInt()
    }
    private val pastPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }
    private val nextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }

    /**
     * Dark plate drawn under the words. It lives here rather than in the layout so
     * it can follow the lyric block instead of the card, and so it fades in as the
     * card's glass fades out (see [CardTransparency]).
     */
    private val scrim = CardScrim()
    private var transparency = CardTransparency.CLEAR

    /** Base type size in sp; grows slightly with the card height. */
    private var textSizeSp = 22f

    var scale = 1f
        set(value) {
            field = value.coerceIn(0.7f, 1.6f)
            invalidate()
        }

    // --------------------------------------------------------------- public API

    /**
     * Sets how see-through the card is: 0 solid, 1 clear, 2 ghost. The words keep
     * their contrast at every level; only the plate behind them changes.
     */
    fun setTransparency(level: Int) {
        transparency = CardTransparency.clamp(level)
        scrim.setScrimAlpha(CardTransparency.scrimAlpha(transparency))
        scrim.setCentre(0.5f)
        invalidate()
    }

    /** 0 solid .. 2 ghost, mirrors the card's [CardTransparency] level. */
    val transparencyLevel: Int get() = transparency

    fun setContent(newLines: List<LyricLine>, index: Int) {
        val changed = index != activeIndex
        lines = newLines
        if (changed) {
            activeIndex = index
            // Only roll when there is a previous line to roll away.
            if (index >= 0 && roll > 0.85f) {
                roll = 0f
                rollVelocity = 0f
                emphasis = 0f
                emphasisVelocity = 0f
                rolling = true
                ensureFrames()
            }
        } else {
            activeIndex = index
        }
        invalidate()
    }

    /** Small legacy hooks the service still calls; kept for API compatibility. */
    var wordByWord = false
        set(value) { field = value }

    fun setPlayhead(positionMs: Long) = Unit

    fun setProgress(fraction: Float) = Unit

    fun setBadge(text: String) = Unit

    // ------------------------------------------------------------------ frames

    private val tick = object : Runnable {
        override fun run() {
            running = false
            if (!isAttachedToWindow) return
            if (stepNow()) ensureFrames()
        }
    }

    private fun ensureFrames() {
        if (running || !isAttachedToWindow || visibility != VISIBLE) return
        running = true
        postInvalidateOnAnimation()
    }

    private fun needsFrames(): Boolean =
        rolling || roll < 0.999f || abs(rollVelocity) > 0.002f ||
            abs(emphasis - 1f) > 0.002f || abs(emphasisVelocity) > 0.002f

    private fun stepNow(): Boolean {
        val now = SystemClock.uptimeMillis()
        val last = lastFrameMs
        lastFrameMs = now
        if (last == 0L) {
            postInvalidateOnAnimation()
            return true
        }
        val dt = ((now - last).coerceIn(0L, 64L)).toFloat() / 1000f
        if (dt <= 0f) return true

        // Roll: a critically damped spring to 1, so the three slots slide rather
        // than jump, and the old line leaves without a visible cut.
        val rollAccel = (1f - roll) * 210f - rollVelocity * 26f
        rollVelocity += rollAccel * dt
        roll = (roll + rollVelocity * dt).coerceIn(0f, 1.12f)
        if (abs(roll - 1f) < 0.002f && abs(rollVelocity) < 0.002f) {
            roll = 1f
            rollVelocity = 0f
            rolling = false
        }

        // Emphasis: a small overshoot so the new line "lands".
        val emphasisAccel = (1f - emphasis) * 240f - emphasisVelocity * 17f
        emphasisVelocity += emphasisAccel * dt
        emphasis = (emphasis + emphasisVelocity * dt).coerceIn(0f, 1.25f)

        invalidate()
        postInvalidateOnAnimation()
        return needsFrames()
    }

    // -------------------------------------------------------------------- draw

    private val slotRow = arrayOfNulls<String>(3)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        if (w <= 0f || height <= 0) return
        val margin = dp(18f)
        val available = w - margin * 2f

        // Scrim first, so the fade never costs the text its contrast.
        if (transparency != CardTransparency.SOLID) {
            scrim.setBounds(0, 0, width, height)
            scrim.draw(canvas)
        }

        // Type follows the card: a short card reads at 21 sp, a tall one at 27 sp.
        textSizeSp = when {
            height < dp(140f) -> 18f
            height < dp(200f) -> 21f
            height < dp(270f) -> 24f
            else -> 27f
        }
        currentPaint.textSize = dp(textSizeSp) * scale
        nextPaint.textSize = dp(textSizeSp * 0.82f) * scale
        pastPaint.textSize = dp(textSizeSp * 0.82f) * scale

        val current = lines.getOrNull(activeIndex)?.text?.ifBlank { "♪" }
        val past = if (activeIndex > 0) lines.getOrNull(activeIndex - 1)?.text else null
        val next = lines.getOrNull(activeIndex + 1)?.text

        val lineHeight = currentPaint.textSize * 1.28f
        val centreY = height / 2f
        // The roll moves the stack up by one line height as it settles.
        val rollOffset = (1f - roll) * lineHeight

        val currentSize = currentPaint.textSize * (0.94f + 0.06f * emphasis.coerceIn(0f, 1f))
        currentPaint.textSize = currentSize

        // Past line: 20 % opacity, smaller, above the current line.
        if (!past.isNullOrBlank()) {
            pastPaint.color = (CardTransparency.pastAlpha(transparency) shl 24) or 0x00FFFFFF
            pastPaint.alpha = (CardTransparency.pastAlpha(transparency) * roll).toInt().coerceIn(0, 255)
            drawWrapped(canvas, past, pastPaint, margin, available, centreY - lineHeight * 1.35f + rollOffset)
        }

        // Current line: crisp white, centred.
        currentPaint.color = 0xFFFFFFFF.toInt()
        currentPaint.alpha = (255 * (0.55f + 0.45f * emphasis.coerceIn(0f, 1f))).toInt().coerceIn(0, 255)
        if (!current.isNullOrBlank()) {
            drawWrapped(canvas, current, currentPaint, margin, available, centreY + rollOffset * 0.15f)
        } else {
            currentPaint.textSize = dp(17f)
            currentPaint.color = 0x80FFFFFF.toInt()
            canvas.drawText("No lyrics for this song", margin, centreY, currentPaint)
        }

        // Next line: 40 % teaser below.
        if (!next.isNullOrBlank()) {
            nextPaint.color = (CardTransparency.nextAlpha(transparency) shl 24) or 0x00FFFFFF
            nextPaint.alpha = (CardTransparency.nextAlpha(transparency) * (0.4f + 0.6f * roll))
                .toInt().coerceIn(0, 255)
            drawWrapped(canvas, next, nextPaint, margin, available, centreY + lineHeight * 1.35f + rollOffset)
        }
    }

    /** Draws [text] wrapped to [available], its block centred on [centreY]. */
    private fun drawWrapped(
        canvas: Canvas,
        text: String,
        paint: Paint,
        left: Float,
        available: Float,
        centreY: Float
    ) {
        val rows = wrap(text, paint, available, 2)
        val lineHeight = paint.textSize * 1.24f
        val block = rows.size * lineHeight
        var baseline = centreY - block / 2f + paint.textSize * 0.78f
        rows.forEach { row ->
            canvas.drawText(row, left, baseline, paint)
            baseline += lineHeight
        }
    }

    private fun wrap(text: String, paint: Paint, maxWidth: Float, maxRows: Int): List<String> {
        if (text.isBlank()) return listOf("♪")
        val rows = ArrayList<String>()
        var builder = StringBuilder()
        for (word in text.split(' ').filter { it.isNotEmpty() }) {
            val candidate = if (builder.isEmpty()) word else "$builder $word"
            if (paint.measureText(candidate) <= maxWidth) {
                builder = StringBuilder(candidate)
            } else {
                if (builder.isNotEmpty()) rows.add(ellipsize(builder.toString(), paint, maxWidth))
                builder = StringBuilder(word)
                if (rows.size == maxRows) break
            }
        }
        if (rows.size < maxRows && builder.isNotEmpty()) {
            rows.add(ellipsize(builder.toString(), paint, maxWidth))
        }
        return if (rows.isEmpty()) listOf(text) else rows
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end).trimEnd() + "…"
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (needsFrames()) ensureFrames()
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
        }
    }
}
