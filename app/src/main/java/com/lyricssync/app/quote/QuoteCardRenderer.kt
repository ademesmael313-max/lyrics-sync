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

    enum class Style(val label: String) {
        GLASS("Glass"), VINYL("Vinyl"), MESH("Mesh")
    }

    data class Options(
        val style: Style = Style.GLASS,
        val textScale: Float = 1f,
        val centred: Boolean = true,
        val showProgress: Boolean = true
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
        rows.forEach { row ->
            canvas.drawText(row, centreX, baseline, paint)
            baseline += lineHeight
        }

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
