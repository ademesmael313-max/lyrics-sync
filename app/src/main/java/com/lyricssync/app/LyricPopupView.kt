package com.lyricssync.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.lyricssync.app.lrc.LyricLine

/**
 * The compact lyric card that floats over other apps: two or three lines, the
 * current one bright, the next one dimmed underneath, with a thin progress rail
 * underneath that keeps filling second by second.
 *
 * Small on purpose - it is a glanceable "now singing" strip, not the full sheet
 * ([SyncView] handles that screen).
 */
class LyricPopupView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var current = ""
    private var next = ""
    private var progress = 0f
    private var hasLyrics = false
    private var badge = ""

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val main = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        color = context.getColor(R.color.lyric_active)
        textSize = dp(16f)
    }
    private val secondary = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        color = context.getColor(R.color.lyric_idle)
        textSize = dp(13f)
    }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        color = context.getColor(R.color.lyric_stamp)
        textSize = dp(9.5f)
    }
    private val sung = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    /** Fills the card with the line being sung now and the one that follows. */
    fun setContent(lines: List<LyricLine>, index: Int) {
        hasLyrics = lines.isNotEmpty()
        lineStart = if (index >= 0) lines.getOrNull(index)?.startMs ?: -1L else -1L
        lineEnd = lines.getOrNull(index + 1)?.startMs ?: -1L
        current = when {
            lines.isEmpty() -> "No lyrics for this song"
            index < 0 -> lines.firstOrNull { it.text.isNotBlank() }?.text.orEmpty()
            else -> lines[index].text
        }
        next = lines.getOrNull(index + 1)?.text.orEmpty()
        invalidate()
    }

    fun setPlayhead(positionMs: Long) {
        playhead = positionMs
        if (wordByWord && lineStart >= 0) invalidate()
    }

    fun setProgress(fraction: Float) {
        progress = fraction.coerceIn(0f, 1f)
        invalidate()
    }

    /** Small label under the lines: "synced", "estimated", ... */
    fun setBadge(text: String) {
        if (badge == text) return
        badge = text
        invalidate()
    }

    /** Word-by-word fill of the current line. */
    var wordByWord = false
        set(value) {
            field = value
            invalidate()
        }

    /** 0.86 small, 1 normal, 1.18 large. */
    var scale = 1f
        set(value) {
            field = value.coerceIn(0.7f, 1.5f)
            invalidate()
        }

    private var playhead = 0L
    private var lineStart = 0L
    private var lineEnd = 0L

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        // The card can be resized, so the lyric area fills whatever space the
        // user dragged out instead of being stuck at 150 dp.
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            dp(150f).toInt()
        }
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val centerX = w / 2f
        val compact = height < dp(170f)
        main.textSize = dp(if (compact) 20f else 27f) * scale
        // Taller cards fit more of the line; keep the block vertically centred.
        val maxRows = if (compact) 3 else (height / (dp(30f) * scale)).toInt().coerceIn(3, 8)
        secondary.textSize = dp(16f) * scale
        chip.textSize = dp(10f)

        // The current line wraps over up to four rows, centred like a lyric card.
        val rows = wrap(current, main, w - dp(44f), maxRows)
        val lineHeight = main.textSize * 1.28f
        val blockHeight = rows.size * lineHeight
        val top = maxOf(dp(26f), (height - blockHeight) / 2f + main.textSize)

        rows.forEachIndexed { index, row ->
            val baseline = top + index * lineHeight
            main.color = context.getColor(R.color.lyric_active)
            canvas.drawText(row, centerX, baseline, main)
        }

        if (wordByWord && lineStart >= 0 && lineEnd > lineStart) {
            drawSungRows(canvas, rows, centerX, top, lineHeight, w)
        }

        if (rows.isEmpty()) {
            secondary.color = context.getColor(R.color.lyric_idle)
            canvas.drawText(current, centerX, top, secondary)
        }

        // Next line, dimmed, under the block.
        if (next.isNotBlank()) {
            secondary.textSize = dp(14f) * scale
            secondary.color = context.getColor(R.color.lyric_idle)
            val nextRows = wrap(next, secondary, w - dp(52f), 1)
            val baseline = top + blockHeight + dp(4f)
            if (baseline < height - dp(18f)) {
                canvas.drawText(nextRows.firstOrNull().orEmpty(), centerX, baseline, secondary)
            }
        }

        if (badge.isNotBlank()) {
            chip.color = context.getColor(R.color.lyric_stamp)
            val baseline = height - dp(8f)
            canvas.drawText(badge, centerX, baseline, chip)
        }
    }

    /** Re-draws the sung portion of every row in the accent colour. */
    private fun drawSungRows(
        canvas: Canvas,
        rows: List<String>,
        centerX: Float,
        top: Float,
        lineHeight: Float,
        width: Float
    ) {
        val fraction = com.lyricssync.app.lrc.WordTiming.progress(lineStart, lineEnd, playhead)
        if (fraction <= 0f) return
        sung.textSize = main.textSize
        sung.color = context.getColor(R.color.accent)
        // Total characters across rows, so the fill flows from row to row.
        val total = rows.sumOf { it.length }
        if (total == 0) return
        var budget = (total * fraction).toInt()
        rows.forEachIndexed { index, row ->
            if (budget <= 0) return
            val take = minOf(budget, row.length)
            val baseline = top + index * lineHeight
            val textWidth = main.measureText(row)
            val left = centerX - textWidth / 2f
            val sungWidth = if (take == row.length) textWidth else main.measureText(row.substring(0, take))
            canvas.save()
            canvas.clipRect(left, baseline - main.textSize * 1.3f, left + sungWidth, baseline + main.textSize * 0.5f)
            canvas.drawText(row, centerX, baseline, sung)
            canvas.restore()
            budget -= take
        }
    }

    /** Greedy word wrap, capped at [maxRows] rows with an ellipsis on the last. */
    private fun wrap(text: String, paint: Paint, maxWidth: Float, maxRows: Int): List<String> {
        if (text.isBlank()) return emptyList()
        val rows = ArrayList<String>()
        val line = StringBuilder()
        for (word in text.split(' ').filter { it.isNotEmpty() }) {
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (paint.measureText(candidate) <= maxWidth) {
                line.clear()
                line.append(candidate)
            } else {
                if (line.isNotEmpty()) rows.add(line.toString())
                line.clear()
                line.append(word)
                if (rows.size == maxRows) break
            }
        }
        if (rows.size < maxRows && line.isNotEmpty()) rows.add(line.toString())
        if (rows.size == maxRows && line.isNotEmpty() && rows.last() != line.toString()) {
            rows[maxRows - 1] = elide(rows[maxRows - 1] + " " + line, paint, maxWidth)
        }
        return rows
    }

    private fun elide(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val dots = "…"
        var end = text.length
        while (end > 0 && paint.measureText(text.substring(0, end) + dots) > maxWidth) end--
        return text.substring(0, end).trimEnd() + dots
    }
}
