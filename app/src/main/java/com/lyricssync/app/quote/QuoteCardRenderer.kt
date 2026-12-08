package com.lyricssync.app.quote

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.lyricssync.app.media.Track
import com.lyricssync.app.ui.ColorPalette
import com.lyricssync.app.ui.Theme

/**
 * Renders a 9:16 story card to a bitmap at any size.
 *
 * Rendering is resolution-independent: every dimension is a fraction of the
 * canvas, so the same code produces the 270×480 preview and a 1080×1920 export
 * without layout differences (`drawToBitmap` is the export path — nothing is
 * clipped because the bitmap *is* the layout, not a screen capture).
 *
 * Three styles, as specified:
 *  - **Glass**: blurred artwork backdrop + frosted card with a hairline border.
 *  - **Vinyl**: a record painted behind, with the lyric on a warm paper panel.
 *  - **Mesh**: three radial blobs of the artwork's palette over a dark base.
 */
object QuoteCardRenderer {

    /** Written by [drawText] so the underline lands under the actual quote block. */
    private var quoteBaseY = 0f
    private var quoteWidth = 0f
    private var quoteSize = 0f

    enum class Style(val label: String) {
        GLASS("Glass"), VINYL("Vinyl"), MESH("Mesh")
    }

    data class Options(
        val style: Style = Style.GLASS,
        val textScale: Float = 1f,
        val centred: Boolean = true,
        val showProgress: Boolean = true,
        /** Neon gradient underline under the lyric line, the story-card signature. */
        val underline: Boolean = true,
        /** Instagram-style top handle + a "Share this moment" CTA at the bottom edge. */
        val frame: Boolean = true,
        /** A handful of floating sparkles over the card. */
        val sparkles: Boolean = true,
        /** One word (or phrase) to lift out of the line, e.g. the hook. */
        val highlightWord: String? = null
    )

    /**
     * Paints [lines] onto [canvas] sized `width × height` (usually 9:16).
     * [artwork] may be null; the palette then falls back to the app accent.
     */
    fun draw(
        canvas: Canvas,
        width: Int,
        height: Int,
        lines: List<String>,
        track: Track?,
        artwork: Bitmap?,
        options: Options,
        accentFallback: Int = 0xFFE8547C.toInt()
    ) {
        val palette = if (artwork != null) ColorPalette.from(artwork) else null
        val accent = palette?.primary ?: accentFallback
        val secondary = palette?.secondary ?: Theme.darken(accentFallback, 0.4f)

        when (options.style) {
            Style.GLASS -> drawGlass(canvas, width, height, artwork, accent, secondary)
            Style.VINYL -> drawVinyl(canvas, width, height, artwork, accent, secondary)
            Style.MESH -> drawMesh(canvas, width, height, artwork, accent, secondary)
        }

        drawText(canvas, width, height, lines, track, options, accent)
        if (options.underline) drawUnderline(canvas, width, height, options, accent, secondary)
        if (options.sparkles) drawSparkles(canvas, width, height, accent)
        if (options.frame) drawStoryFrame(canvas, width, height, accent)
        drawWatermark(canvas, width, height)
    }

    /** Renders straight to a bitmap — the export path. */
    fun drawToBitmap(
        width: Int,
        height: Int,
        lines: List<String>,
        track: Track?,
        artwork: Bitmap?,
        options: Options,
        accentFallback: Int = 0xFFE8547C.toInt()
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        draw(canvas, width, height, lines, track, artwork, options, accentFallback)
        return bitmap
    }

    // ------------------------------------------------------------------ styles

    private fun drawGlass(canvas: Canvas, w: Int, h: Int, art: Bitmap?, accent: Int, secondary: Int) {
        val base = Paint(Paint.ANTI_ALIAS_FLAG)
        base.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(Theme.darken(accent, 0.15f), Theme.darken(secondary, 0.35f), 0xFF0B0D11.toInt()),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), base)

        // Blurred cover: downscale into a tiny buffer then stretch back.
        if (art != null) {
            val tiny = Bitmap.createScaledBitmap(art, 24, 24, true)
            val soft = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 0x8C }
            canvas.drawBitmap(tiny, null, Rect(0, 0, w, h), soft)
            tiny.recycle()
        }

        // Frosted panel over the lower half.
        val panel = RectF(w * 0.08f, h * 0.30f, w * 0.92f, h * 0.72f)
        val glass = Paint(Paint.ANTI_ALIAS_FLAG)
        glass.shader = LinearGradient(
            panel.left, panel.top, panel.left, panel.bottom,
            intArrayOf(0x3DFFFFFF, 0x14FFFFFF), null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(panel, w * 0.05f, w * 0.05f, glass)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = Math.max(1f, w * 0.003f)
            color = 0x40FFFFFF
        }
        canvas.drawRoundRect(panel, w * 0.05f, w * 0.05f, border)

        // Album thumbnail in the panel's corner.
        drawThumb(canvas, art, panel.right - w * 0.16f, panel.bottom - w * 0.16f, w * 0.11f)
    }

    private fun drawVinyl(canvas: Canvas, w: Int, h: Int, art: Bitmap?, accent: Int, secondary: Int) {
        val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        bg.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xFF1A1512.toInt(), 0xFF0C0A09.toInt()),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)

        // Record behind the panel.
        val cx = w * 0.5f
        val cy = h * 0.26f
        val radius = w * 0.44f
        val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF141416.toInt() }
        canvas.drawCircle(cx, cy, radius, disc)
        val groove = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = Math.max(1f, w * 0.0018f)
            color = 0x22FFFFFF
        }
        var r = radius * 0.38f
        while (r < radius * 0.98f) {
            canvas.drawCircle(cx, cy, r, groove)
            r += w * 0.009f
        }
        // Label: the artwork, or the accent.
        val labelRadius = radius * 0.34f
        if (art != null) {
            canvas.save()
            val clip = Path().apply { addCircle(cx, cy, labelRadius, Path.Direction.CW) }
            canvas.clipPath(clip)
            canvas.drawBitmap(art, null, RectF(cx - labelRadius, cy - labelRadius, cx + labelRadius, cy + labelRadius), Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.restore()
        } else {
            canvas.drawCircle(cx, cy, labelRadius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent })
        }
        canvas.drawCircle(cx, cy, radius * 0.03f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0A0A0B.toInt() })

        // Warm paper panel for the lyric.
        val panel = RectF(w * 0.08f, h * 0.52f, w * 0.92f, h * 0.78f)
        canvas.drawRoundRect(panel, w * 0.02f, w * 0.02f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF3EEE4.toInt()
        })
    }

    private fun drawMesh(canvas: Canvas, w: Int, h: Int, art: Bitmap?, accent: Int, secondary: Int) {
        val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0E1016.toInt() }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), base)
        val blob = Paint(Paint.ANTI_ALIAS_FLAG)
        val third = ColorPalette.mix(accent, secondary, 0.5f)
        listOf(
            Triple(w * 0.2f, h * 0.18f, accent),
            Triple(w * 0.85f, h * 0.42f, third),
            Triple(w * 0.35f, h * 0.85f, secondary)
        ).forEach { (x, y, colour) ->
            blob.shader = RadialGradient(
                x, y, w * 0.75f,
                intArrayOf(Theme.withAlpha(colour, 0xCC), Theme.withAlpha(colour, 0x00)),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), blob)
        }
        // Artwork echo, very faint.
        if (art != null) {
            val ghost = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 0x3C }
            canvas.drawBitmap(art, null, Rect(0, 0, w, h), ghost)
        }
    }

    // ------------------------------------------------------------------- text

    private fun drawText(
        canvas: Canvas,
        w: Int,
        h: Int,
        lines: List<String>,
        track: Track?,
        options: Options,
        accent: Int
    ) {
        val vinyl = options.style == Style.VINYL
        val ink = if (vinyl) 0xFF1A1512.toInt() else 0xFFFFFFFF.toInt()
        val sub = if (vinyl) 0xB31A1512.toInt() else 0xB3FFFFFF.toInt()

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            color = ink
            textAlign = if (options.centred) Paint.Align.CENTER else Paint.Align.LEFT
        }
        val centreX = if (options.centred) w / 2f else w * 0.14f
        val inner = if (options.centred) w * 0.76f else w * 0.72f

        // Fit the quote: start large, shrink until it wraps into the space.
        val base = if (vinyl) h * 0.045f else h * 0.052f
        var size = base * options.textScale
        val top = if (vinyl) h * 0.56f else h * 0.36f
        val bottom = if (vinyl) h * 0.75f else h * 0.62f
        var rows: List<String>
        while (true) {
            paint.textSize = size
            val lineHeight = size * 1.22f
            rows = wrap(lines, paint, inner)
            if (rows.size * lineHeight <= (bottom - top) || size < base * 0.45f) break
            size *= 0.94f
        }
        val lineHeight = size * 1.22f
        val block = rows.size * lineHeight
        var baseline = top + (bottom - top - block) / 2f + size * 0.82f
        // The highlight word is drawn a touch warmer so the hook reads at thumb size.
        val highlight = options.highlightWord?.trim()?.takeIf { it.isNotEmpty() }
        rows.forEach { row ->
            if (highlight != null) {
                drawRowWithHighlight(canvas, row, highlight, centreX, baseline, paint, options, accent)
            } else {
                canvas.drawText(row, centreX, baseline, paint)
            }
            baseline += lineHeight
        }
        // Where the underline goes: the last row's baseline, sized to the widest row.
        quoteBaseY = baseline - lineHeight
        quoteWidth = rows.maxOfOrNull { paint.measureText(it) } ?: 0f
        quoteSize = size

        // Track + artist under the quote.
        val meta = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            color = sub
            textSize = size * 0.34f
            textAlign = if (options.centred) Paint.Align.CENTER else Paint.Align.LEFT
        }
        val artist = track?.artist.orEmpty()
        val title = track?.title.orEmpty()
        val metaText = listOf(title, artist).filter { it.isNotBlank() }.joinToString("  ·  ")
        if (metaText.isNotBlank()) {
            canvas.drawText(metaText, centreX, h * 0.83f, meta)
        }
        if (options.showProgress) {
            val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Theme.withAlpha(accent, 0xCC) }
            val barWidth = w * 0.22f
            val left = if (options.centred) w / 2f - barWidth / 2f else w * 0.14f
            canvas.drawRoundRect(
                RectF(left, h * 0.865f, left + barWidth, h * 0.868f),
                h * 0.004f, h * 0.004f, bar
            )
        }
    }

    /**
     * Draws one row, splitting it so [highlight] is painted in the accent and
     * slightly warmer — the "one line that matters" treatment story cards need.
     */
    private fun drawRowWithHighlight(
        canvas: Canvas,
        row: String,
        highlight: String,
        centreX: Float,
        baseline: Float,
        paint: Paint,
        options: Options,
        accent: Int
    ) {
        val at = row.indexOf(highlight, ignoreCase = true)
        if (at < 0) {
            canvas.drawText(row, centreX, baseline, paint)
            return
        }
        val before = row.substring(0, at)
        val word = row.substring(at, at + highlight.length)
        val after = row.substring(at + highlight.length)
        val total = paint.measureText(row)
        val left = if (options.centred) centreX - total / 2f else centreX
        val ink = paint.color
        val wBefore = paint.measureText(before)
        val wWord = paint.measureText(word)
        canvas.drawText(before, left, baseline, paint)
        val warm = Paint(paint)
        warm.color = mixInk(ink, accent)
        canvas.drawText(word, left + wBefore, baseline, warm)
        canvas.drawText(after, left + wBefore + wWord, baseline, paint)
    }

    /** Keeps the highlight legible on both the dark and the paper styles. */
    private fun mixInk(ink: Int, accent: Int): Int {
        val dark = android.graphics.Color.red(ink) < 0x80
        return if (dark) Theme.darken(accent, 0.55f) else Theme.withAlpha(accent, 0xFF)
    }

    /** Two-stop neon underline: accent → secondary, centred under the quote. */
    private fun drawUnderline(
        canvas: Canvas,
        w: Int,
        h: Int,
        options: Options,
        accent: Int,
        secondary: Int
    ) {
        if (quoteWidth <= 0f) return
        val y = (quoteBaseY + quoteSize * 0.55f).coerceAtMost(h * 0.72f)
        val thickness = h * 0.006f
        val span = (quoteWidth * 0.55f).coerceAtLeast(w * 0.22f).coerceAtMost(w * 0.6f)
        val left = if (options.centred) w / 2f - span / 2f else w * 0.14f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            left, y, left + span, y,
            intArrayOf(accent, Theme.withAlpha(secondary, 0xFF), accent),
            null, Shader.TileMode.CLAMP
        )
        // Glow first, then the crisp bar on top.
        val glow = Paint(paint)
        glow.alpha = 0x66
        canvas.drawRoundRect(
            RectF(left - span * 0.05f, y - thickness * 2.2f, left + span + span * 0.05f, y + thickness * 2.2f),
            thickness * 2.2f, thickness * 2.2f, glow
        )
        canvas.drawRoundRect(
            RectF(left, y - thickness / 2f, left + span, y + thickness / 2f),
            thickness, thickness, paint
        )
    }

    /** A few deterministic sparkles: small, low-contrast, never over the words. */
    private fun drawSparkles(canvas: Canvas, w: Int, h: Int, accent: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Theme.withAlpha(accent, 0xAA)
        // Fixed positions so the preview and the export are identical, and so the
        // same lyric always shares as the same card.
        val spots = listOf(
            0.12f to 0.16f, 0.86f to 0.24f, 0.22f to 0.44f,
            0.78f to 0.62f, 0.16f to 0.78f, 0.9f to 0.86f
        )
        spots.forEachIndexed { index, (fx, fy) ->
            val radius = w * (if (index % 2 == 0) 0.006f else 0.004f)
            paint.alpha = if (index % 2 == 0) 0xAA else 0x66
            canvas.drawCircle(w * fx, h * fy, radius, paint)
            // A tiny cross-hair on the brighter ones, for a "sparkle" read.
            if (index % 3 == 0) {
                val arm = radius * 3.2f
                paint.strokeWidth = Math.max(1f, w * 0.0015f)
                canvas.drawLine(w * fx - arm, h * fy, w * fx + arm, h * fy, paint)
                canvas.drawLine(w * fx, h * fy - arm, w * fx, h * fy + arm, paint)
            }
        }
    }

    /**
     * The story chrome: a pill handle at the top (Instagram's affordance) and a
     * "Share this moment" CTA pill at the bottom edge.
     */
    private fun drawStoryFrame(canvas: Canvas, w: Int, h: Int, accent: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // Top handle: the thin capsule a story shows before it is shared.
        paint.color = 0x40FFFFFF
        val handleW = w * 0.12f
        val handleH = h * 0.0035f
        canvas.drawRoundRect(
            RectF(w / 2f - handleW / 2f, h * 0.024f, w / 2f + handleW / 2f, h * 0.024f + handleH),
            handleH, handleH, paint
        )

        // CTA pill.
        val label = "Share this moment"
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textSize = h * 0.019f
            color = 0xFF10121A.toInt()
            textAlign = Paint.Align.CENTER
        }
        val pillW = text.measureText(label) + h * 0.055f
        val pillH = h * 0.042f
        val pill = RectF(w / 2f - pillW / 2f, h * 0.90f, w / 2f + pillW / 2f, h * 0.90f + pillH)
        paint.color = 0xFFF4F6FB.toInt()
        canvas.drawRoundRect(pill, pillH / 2f, pillH / 2f, paint)
        val baseline = pill.centerY() - (text.ascent() + text.descent()) / 2f
        canvas.drawText(label, pill.centerX(), baseline, text)
        // A hairline accent under the CTA ties it to the underline.
        paint.color = Theme.withAlpha(accent, 0x66)
        canvas.drawRoundRect(
            RectF(pill.left + pillW * 0.18f, pill.bottom + h * 0.008f,
                pill.right - pillW * 0.18f, pill.bottom + h * 0.008f + h * 0.002f),
            h * 0.001f, h * 0.001f, paint
        )
        // Keep options referenced: the frame respects centred vs left in the CTA's
        // internal alignment only, which is intentional (a story CTA is always centred).
    }

    private fun drawThumb(canvas: Canvas, art: Bitmap?, x: Float, y: Float, radius: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (art != null) {
            canvas.save()
            canvas.clipPath(Path().apply { addCircle(x, y, radius, Path.Direction.CW) })
            canvas.drawBitmap(
                art, null,
                RectF(x - radius, y - radius, x + radius, y + radius),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
            canvas.restore()
        } else {
            paint.color = 0x33FFFFFF
            canvas.drawCircle(x, y, radius, paint)
        }
    }

    /** Small "Lyrics Sync" mark, bottom-left, so shared cards credit the player. */
    private fun drawWatermark(canvas: Canvas, w: Int, h: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            color = 0x8CFFFFFF.toInt()
            textSize = h * 0.022f
            textAlign = Paint.Align.LEFT
        }
        canvas.drawText("LYRICS SYNC", w * 0.09f, h * 0.945f, paint)
        // A dot + bar mark, like a tiny logo.
        val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x8CFFFFFF.toInt() }
        canvas.drawCircle(w * 0.075f, h * 0.9385f, h * 0.004f, mark)
    }

    private fun wrap(lines: List<String>, paint: Paint, maxWidth: Float): List<String> {
        val rows = ArrayList<String>()
        lines.forEach { line ->
            if (line.isBlank()) return@forEach
            var builder = StringBuilder()
            line.split(' ').filter { it.isNotEmpty() }.forEach { word ->
                val candidate = if (builder.isEmpty()) word else "$builder $word"
                if (paint.measureText(candidate) <= maxWidth) {
                    builder = StringBuilder(candidate)
                } else {
                    if (builder.isNotEmpty()) rows.add(builder.toString())
                    builder = StringBuilder(word)
                }
            }
            if (builder.isNotEmpty()) rows.add(builder.toString())
        }
        return rows
    }
}
