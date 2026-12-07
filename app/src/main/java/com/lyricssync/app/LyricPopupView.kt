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
    private val rail = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val accent = context.getColor(R.color.accent)

    /** Fills the card with the line being sung now and the one that follows. */
    fun setContent(lines: List<LyricLine>, index: Int) {
        hasLyrics = lines.isNotEmpty()
        current = when {
            lines.isEmpty() -> "No lyrics for this song"
            index < 0 -> lines.firstOrNull { it.text.isNotBlank() }?.text.orEmpty()
            else -> lines[index].text
        }
        next = lines.getOrNull(index + 1)?.text.orEmpty()
        invalidate()
    }

    fun setProgress(fraction: Float) {
        progress = fraction.coerceIn(0f, 1f)
        invalidate()
    }

    /** Small label on the right of the rail: "synced", "estimated", ... */
    fun setBadge(text: String) {
        if (badge == text) return
        badge = text
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, dp(84f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val mid = dp(34f)

        main.textSize = dp(16f)
        val one = elide(current, main, w - dp(28f))
        canvas.drawText(one, w / 2f, mid, main)

        if (next.isNotBlank()) {
            val two = elide(next, secondary, w - dp(28f))
            canvas.drawText(two, w / 2f, mid + dp(21f), secondary)
        } else if (!hasLyrics) {
            canvas.drawText("Tap to fetch lyrics", w / 2f, mid + dp(21f), secondary)
        }

        // Progress rail.
        val railTop = height - dp(12f)
        rail.strokeWidth = dp(2f)
        rail.color = context.getColor(R.color.divider)
        canvas.drawRect(dp(16f), railTop, w - dp(16f), railTop + dp(2f), rail)
        rail.color = accent
        canvas.drawRect(dp(16f), railTop, dp(16f) + (w - dp(32f)) * progress, railTop + dp(2f), rail)

        if (badge.isNotBlank()) {
            canvas.drawText(badge, w / 2f, railTop - dp(6f) - (chip.descent() + chip.ascent()) / 2f + dp(4f), chip)
        }
    }

    private fun elide(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val dots = "…"
        var end = text.length
        while (end > 0 && paint.measureText(text.substring(0, end) + dots) > maxWidth) end--
        return text.substring(0, end).trimEnd() + dots
    }
}
