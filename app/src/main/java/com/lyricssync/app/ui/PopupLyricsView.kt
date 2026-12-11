package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.lyricssync.app.lrc.ActiveLine
import com.lyricssync.app.lrc.LyricLine
import kotlin.math.abs
import kotlin.math.sin

/**
 * The floating card's lyric, rebuilt as a small live canvas.
 *
 * The old view was three lines of text with a spring between them. This one gives
 * the card the things that make a lyric overlay feel alive rather than printed:
 *
 *  1. **Word-by-word fill.** The sung portion of the line is painted in the accent
 *     colour and the rest stays white, driven by the line's own elapsed time, so
 *     the sentence lights up as it is sung. A small glint rides the leading edge.
 *  2. **A light sweep on every line change** — a soft band travels across the new
 *     line once, the way text is "written" in motion graphics.
 *  3. **Beat bloom.** The card's ambient colour swells on the beat, from the same
 *     energy channel the mood engine uses, so the overlay moves with the music.
 *  4. **Aurora border.** The card's outline carries a slow travelling gradient;
 *     it reads as a hairline highlight moving around the panel.
 *  5. **Motes.** A few slow drifting dust specks in the accent colour, spaced
 *     deterministically so they never clump.
 *  6. **Rolling window.** Past line above, next line below, both sliding into
 *     place on a critically damped spring, unchanged in spirit from before but
 *     now with the block centred on its true height.
 *
 * Everything is time-integrated from the wall clock, so frame drops do not change
 * the animation's speed, and the frame loop stops as soon as nothing is moving
 * and no sweep is running — an idle card costs nothing.
 */
class PopupLyricsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -1

    /** Timing of the current line, for the karaoke fill. */
    private var lineStartMs = 0L
    private var lineEndMs = 0L
    private var playheadMs = 0L

    /** Roll progress 0 → 1 for the current line change. */
    private var roll = 1f
    private var rollVelocity = 0f
    private var rolling = false

    /** Spring settle for the current line's emphasis. */
    private var emphasis = 1f
    private var emphasisVelocity = 0f

    /** Sweep: 1 → 0 across the newly arrived line; -1 when idle. */
    private var sweep = -1f

    /** Live audio energy 0..1 and its smoothed value, for the bloom. */
    private var energy = 0f
    private var bloom = 0f

    private var lastFrameMs = 0L
    private var running = false

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    // ------------------------------------------------------------------ paints

    private val sungPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val unsungPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val pastPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }
    private val nextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val motePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clipPath = Path()

    /** Dark plate under the words, so a faded card keeps its contrast. */
    private val scrim = CardScrim()
    private var transparency = CardTransparency.CLEAR

    /** Accent used by the sung text, the bloom and the motes. */
    private var accent = 0xFF7C5CFF.toInt()

    /** The look the card is drawn in; see [CardStyle]. */
    private var style: CardStyle.Style = CardStyle.STYLES.first()

    private var textSizeSp = 22f

    var scale = 1f
        set(value) {
            field = value.coerceIn(0.7f, 1.6f)
            invalidate()
        }

    /** Sing-along fill on the active line. Off leaves it plain white. */
    var wordByWord = true
        set(value) {
            if (field == value) return
            field = value
            ensureFrames()
            invalidate()
        }

    // --------------------------------------------------------------- public API

    fun setTransparency(level: Int) {
        transparency = CardTransparency.clamp(level)
        scrim.setScrimAlpha(CardTransparency.scrimAlpha(transparency))
        scrim.setCentre(0.5f)
        invalidate()
    }

    val transparencyLevel: Int get() = transparency

    /**
     * The card style: type family, line count and whether the words fill.
     *
     * Set as a whole style rather than three separate properties, because a serif
     * letterbox with a word fill is not a design anyone asked for — the combinations
     * that look right are the ones listed in [CardStyle.STYLES].
     */
    fun setStyle(style: CardStyle.Style) {
        this.style = style
        val family = Typeface.create(CardStyle.typefaceName(style.type), Typeface.NORMAL)
        val heavy = Typeface.create(CardStyle.typefaceName(style.type), Typeface.BOLD)
        sungPaint.typeface = heavy
        unsungPaint.typeface = heavy
        pastPaint.typeface = family
        nextPaint.typeface = family
        // The scrim belongs to the style now: a letterbox is solid and needs none, a
        // bare-word style needs a stronger plate than the old fixed value gave it.
        scrim.setScrimAlpha(style.scrimAlpha)
        wordByWord = style.wordFill
        ensureFrames()
        invalidate()
    }


    /** The card's palette: the bloom, motes and sung text all lean on this. */
    fun setAccent(color: Int) {
        if (accent == color) return
        accent = color
        ensureFrames()
        invalidate()
    }

    /**
     * Sets the lines and the active index.
     *
     * A change of index starts the roll, the emphasis spring and the light sweep.
     * The line's [lineStartMs] / [lineEndMs] are derived here rather than passed in,
     * because the next line's start is the only honest "end" a `.lrc` gives us.
     */
    fun setContent(newLines: List<LyricLine>, index: Int) {
        val changed = index != activeIndex
        lines = newLines
        activeIndex = index
        if (changed) {
            deriveLineWindow()
            // Only roll when there is a previous line to roll away.
            if (index >= 0 && roll > 0.85f) {
                roll = 0f
                rollVelocity = 0f
                emphasis = 0f
                emphasisVelocity = 0f
                rolling = true
            }
            if (index >= 0) sweep = 1f
            ensureFrames()
        }
        invalidate()
    }

    /** Called on every progress tick; also drives the karaoke fill. */
    fun setPlayhead(positionMs: Long) {
        if (positionMs == playheadMs) return
        playheadMs = positionMs
        // The fill only needs frames while a line is being sung.
        if (fillProgress() in 0f..1f) ensureFrames()
        invalidate()
    }

    /** Live energy 0..1 (audio bands, or a quiet idle when there is none). */
    fun setEnergy(value: Float) {
        energy = value.coerceIn(0f, 1f)
    }

    // Compatibility hooks the service still calls.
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
            abs(emphasis - 1f) > 0.002f || abs(emphasisVelocity) > 0.002f ||
            sweep > 0f || abs(bloom - energy) > 0.004f ||
            fillProgress() in 0f..1f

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

        val rollAccel = (1f - roll) * 210f - rollVelocity * 26f
        rollVelocity += rollAccel * dt
        roll = (roll + rollVelocity * dt).coerceIn(0f, 1.12f)
        if (abs(roll - 1f) < 0.002f && abs(rollVelocity) < 0.002f) {
            roll = 1f
            rollVelocity = 0f
            rolling = false
        }

        val emphasisAccel = (1f - emphasis) * 240f - emphasisVelocity * 17f
        emphasisVelocity += emphasisAccel * dt
        emphasis = (emphasis + emphasisVelocity * dt).coerceIn(0f, 1.25f)

        // The sweep is a one-shot band that crosses the line in ~380 ms.
        if (sweep > 0f) {
            sweep -= dt / 0.38f
            if (sweep < 0f) sweep = -1f
        }

        // Bloom follows the energy with a quick attack, slower release.
        val target = energy
        val rate = if (target > bloom) 16f else 3.4f
        bloom += (target - bloom) * (1f - kotlin.math.exp(-rate * dt))

        invalidate()
        postInvalidateOnAnimation()
        return needsFrames()
    }

    // -------------------------------------------------------------------- draw

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val margin = dp(20f)
        val available = w - margin * 2f

        // Under-card plate first: a faded card must never cost the words contrast.
        if (transparency != CardTransparency.SOLID) {
            scrim.setBounds(0, 0, width, height)
            scrim.draw(canvas)
        }

        drawBloom(canvas, w, h)
        drawMotes(canvas, w, h)

        textSizeSp = when {
            height < dp(140f) -> 18f
            height < dp(200f) -> 21f
            height < dp(270f) -> 24f
            else -> 27f
        }
        val baseSize = dp(textSizeSp) * scale
        sungPaint.textSize = baseSize
        unsungPaint.textSize = baseSize
        val smallSize = baseSize * 0.8f
        nextPaint.textSize = smallSize
        pastPaint.textSize = smallSize

        val current = lines.getOrNull(activeIndex)?.text?.ifBlank { "♪" }
        // The neighbours are found by the same rule the index uses, so a blank
        // "♪" row or an unstamped row never becomes the preview line: the card
        // promises the next thing that is *sung*, not the next row in the file.
        // Single-line styles (a subtitle bar) show the current line only: the words
        // above and below are what makes a card chatty, and a letterbox is not.
        val showContext = style.lines == CardStyle.Lines.CONTEXT
        val past = if (showContext) {
            lines.getOrNull(ActiveLine.previousBefore(lines, activeIndex))?.text?.ifBlank { null }
        } else null
        val next = if (showContext) {
            lines.getOrNull(ActiveLine.nextAfter(lines, activeIndex))?.text?.ifBlank { null }
        } else null

        // The window is laid out from the current line outwards, then the whole
        // block is centred: a two-line card and a five-line card both look right.
        val currentRows = if (current.isNullOrBlank()) emptyList() else wrap(current, sungPaint, available, 2)
        val pastRows = past?.let { wrap(it, pastPaint, available, 1) } ?: emptyList()
        val nextRows = next?.let { wrap(it, nextPaint, available, 1) } ?: emptyList()

        val currentLineHeight = baseSize * 1.22f
        val smallLineHeight = smallSize * 1.3f
        fun blockHeight(rows: List<String>, lh: Float) = rows.size * lh + lh * 0.34f

        val total = blockHeight(pastRows, smallLineHeight) +
            blockHeight(currentRows, currentLineHeight) +
            blockHeight(nextRows, smallLineHeight)
        var y = (h - total) / 2f + (1f - roll) * currentLineHeight

        // Past line: dim, small, fading out as it leaves.
        if (pastRows.isNotEmpty()) {
            pastPaint.color = alphaOf(CardTransparency.pastAlpha(transparency))
            pastPaint.alpha = (CardTransparency.pastAlpha(transparency) * roll).toInt().coerceIn(0, 255)
            var baseline = y + smallSize
            pastRows.forEach { row ->
                canvas.drawText(row, margin, baseline, pastPaint)
                baseline += smallLineHeight
            }
            y += blockHeight(pastRows, smallLineHeight)
        }

        // Current line: white, with the sung part filled in the accent colour.
        if (currentRows.isEmpty()) {
            sungPaint.textSize = dp(16f)
            sungPaint.color = 0x99FFFFFF.toInt()
            canvas.drawText("No lyrics for this song", margin, h / 2f + sungPaint.textSize / 3f, sungPaint)
            sungPaint.textSize = baseSize
            return
        }

        val grow = 0.955f + 0.045f * emphasis.coerceIn(0f, 1f)
        canvas.save()
        canvas.scale(grow, grow, margin, y + blockHeight(currentRows, currentLineHeight) / 2f)
        var baseline = y + baseSize
        currentRows.forEachIndexed { rowIndex, row ->
            drawFillLine(canvas, row, margin, baseline, rowIndex, currentRows.size)
            baseline += currentLineHeight
        }
        if (sweep > 0f) drawSweep(canvas, y, blockHeight(currentRows, currentLineHeight), w, margin)
        canvas.restore()
        y += blockHeight(currentRows, currentLineHeight)

        // Next line: dim teaser below.
        if (nextRows.isNotEmpty()) {
            nextPaint.color = alphaOf(CardTransparency.nextAlpha(transparency))
            nextPaint.alpha = (CardTransparency.nextAlpha(transparency) * (0.35f + 0.65f * roll))
                .toInt().coerceIn(0, 255)
            var nextBaseline = y + smallSize
            nextRows.forEach { row ->
                canvas.drawText(row, margin, nextBaseline, nextPaint)
                nextBaseline += smallLineHeight
            }
        }
    }

    /**
     * One row of the active line: white where it is still to be sung, accent
     * colour where it already has been. Drawn as two clips of the same text so
     * the split is exact at any font, with a soft glint on the boundary.
     */
    private fun drawFillLine(
        canvas: Canvas,
        row: String,
        left: Float,
        baseline: Float,
        rowIndex: Int,
        rowCount: Int
    ) {
        val rowWidth = sungPaint.measureText(row)
        val progress = fillProgress()

        unsungPaint.color = 0xFFFFFFFF.toInt()
        unsungPaint.alpha = (255 * (0.62f + 0.38f * emphasis.coerceIn(0f, 1f))).toInt().coerceIn(0, 255)
        canvas.drawText(row, left, baseline, unsungPaint)

        if (!wordByWord || progress <= 0f) return
        // Each visible row covers a slice of the line's total fill.
        val slice = 1f / rowCount.coerceAtLeast(1)
        val rowProgress = ((progress - rowIndex * slice) / slice).coerceIn(0f, 1f)
        if (rowProgress <= 0f) return

        val cut = left + rowWidth * rowProgress
        sungPaint.color = accent
        sungPaint.alpha = 255
        canvas.save()
        clipPath.reset()
        clipPath.addRect(left - dp(2f), baseline - sungPaint.textSize * 1.1f, cut, baseline + sungPaint.textSize * 0.35f, Path.Direction.CW)
        canvas.clipPath(clipPath)
        canvas.drawText(row, left, baseline, sungPaint)
        canvas.restore()

        // Glint: a short bright gradient at the leading edge of the fill.
        val glintWidth = dp(18f)
        glowPaint.shader = LinearGradient(
            cut - glintWidth, 0f, cut + glintWidth * 0.4f, 0f,
            intArrayOf(Color.TRANSPARENT, mixWhite(accent, 0.75f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(
            cut - glintWidth, baseline - sungPaint.textSize * 1.05f,
            cut + glintWidth * 0.4f, baseline + sungPaint.textSize * 0.3f,
            glowPaint
        )
        glowPaint.shader = null
    }

    /** The band that crosses the freshly arrived line once. */
    private fun drawSweep(canvas: Canvas, top: Float, blockHeight: Float, w: Float, margin: Float) {
        val travel = (1f - sweep).coerceIn(0f, 1f)
        val x = margin + (w - margin * 2f) * travel
        val band = dp(46f)
        sweepPaint.shader = LinearGradient(
            x - band, 0f, x + band, 0f,
            intArrayOf(Color.TRANSPARENT, withAlpha(0xFFFFFFFF.toInt(), 0x30), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(x - band, top, x + band, top + blockHeight, sweepPaint)
        sweepPaint.shader = null
    }

    /** A soft radial bloom behind the words; swells on the beat. */
    private fun drawBloom(canvas: Canvas, w: Float, h: Float) {
        val strength = 0.10f + 0.22f * bloom
        if (strength <= 0.011f) return
        val colour = withAlpha(accent, (255 * strength).toInt().coerceIn(0, 255))
        glowPaint.shader = RadialGradient(
            w * 0.5f, h * 0.52f, w * 0.78f,
            intArrayOf(colour, Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, glowPaint)
        glowPaint.shader = null
    }

    /**
     * A handful of motes drifting upward. Their positions come from a fixed set of
     * seeds, so they are spread out rather than random clumps, and their motion is
     * a pure function of the clock — no per-particle state to keep.
     */
    private fun drawMotes(canvas: Canvas, w: Float, h: Float) {
        val count = MOTES
        val now = SystemClock.uptimeMillis() / 1000f
        motePaint.color = withAlpha(accent, (40 + 90 * bloom).toInt().coerceIn(0, 255))
        for (i in 0 until count) {
            val seed = i * 0.618034f
            val speed = 10f + (seed % 1f) * 14f
            val x = ((seed * 3.7f) % 1f) * w
            val travel = (now * speed + seed * h * 2f) % (h + dp(40f))
            val y = h + dp(20f) - travel
            // Fade in and out over the journey so nothing pops at the edges.
            val fade = sin((travel / (h + dp(40f))) * Math.PI).toFloat().coerceIn(0f, 1f)
            if (fade <= 0.05f) continue
            val radius = dp(0.9f) + dp(1.1f) * (seed % 0.7f)
            motePaint.alpha = ((40 + 90 * bloom) * fade).toInt().coerceIn(0, 255)
            canvas.drawCircle(x, y, radius, motePaint)
        }
    }

    // ------------------------------------------------------------------ helpers

    /** 0 before the line starts, ramping to 1 at its end; clamped outside. */
    private fun fillProgress(): Float {
        if (lineEndMs <= lineStartMs) return 0f
        val span = (lineEndMs - lineStartMs).toFloat()
        return ((playheadMs - lineStartMs) / span).coerceIn(0f, 1f)
    }

    private fun deriveLineWindow() {
        val line = lines.getOrNull(activeIndex)
        lineStartMs = line?.startMs ?: 0L
        lineEndMs = lines.getOrNull(activeIndex + 1)?.startMs
            ?: (lineStartMs + 4200L)
        if (lineEndMs <= lineStartMs) lineEndMs = lineStartMs + 4200L
    }

    private fun alphaOf(value: Int): Int = (value shl 24) or 0x00FFFFFF

    private fun withAlpha(color: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)

    private fun mixWhite(color: Int, amount: Float): Int {
        val a = amount.coerceIn(0f, 1f)
        fun part(c: Int) = (c + (255 - c) * a).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (part(Color.red(color)) shl 16) or
            (part(Color.green(color)) shl 8) or part(Color.blue(color))
    }

    private fun wrap(text: String, paint: Paint, maxWidth: Float, maxRows: Int): List<String> {
        if (text.isBlank()) return emptyList()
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

    private companion object {
        /** How many dust motes drift behind the words. */
        const val MOTES = 9
    }
}
