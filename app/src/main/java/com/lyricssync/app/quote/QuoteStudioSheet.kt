package com.lyricssync.app.quote

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.media.Track
import com.lyricssync.app.ui.Artwork
import com.lyricssync.app.ui.Sheets
import com.lyricssync.app.ui.Theme

/**
 * The Quote Studio: pick 1–4 lyric lines, choose a style, tweak size/alignment,
 * then share a real 1080×1920 PNG through the system share sheet.
 *
 * The preview is the *same* renderer at 270×480, so what the user sees is exactly
 * what exports — no separate layout to drift out of sync.
 */
object QuoteStudioSheet {

    /** 9:16, Instagram/WhatsApp story size. */
    private const val EXPORT_WIDTH = 1080
    private const val EXPORT_HEIGHT = 1920

    fun show(activity: Activity, lines: List<String>, track: Track?, hookWord: String? = null) {
        if (lines.isEmpty()) {
            Toast.makeText(activity, "Pick at least one lyric line", Toast.LENGTH_SHORT).show()
            return
        }
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        // The picked hook comes pre-filled; the user can clear or change it.
        var options = QuoteCardRenderer.Options(highlightWord = hookWord)
        var artwork: Bitmap? = null
        var exported: Bitmap? = null

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = activity.getDrawable(com.lyricssync.app.R.drawable.bg_sheet)
            tag = "card"
            setPadding(dp(18), dp(16), dp(18), dp(18))
        }

        column.addView(TextView(activity).apply {
            text = "Quote studio"
            setTextColor(colors.textPrimary)
            textSize = 19f
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        })
        column.addView(TextView(activity).apply {
            text = "${lines.size} line${if (lines.size == 1) "" else "s"} · 9:16 story card"
            setTextColor(colors.textSecondary)
            textSize = 12.5f
            setPadding(0, dp(2), 0, dp(10))
        })

        // Preview: rendered at a third of the export size, then scaled up.
        val preview = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }
        val previewCard = Bitmap.createBitmap(EXPORT_WIDTH / 4, EXPORT_HEIGHT / 4, Bitmap.Config.ARGB_8888)
        val previewCanvas = Canvas(previewCard)

        fun repaint() {
            QuoteCardRenderer.draw(
                previewCanvas,
                previewCard.width,
                previewCard.height,
                lines,
                track,
                artwork,
                options,
                colors.accent
            )
            preview.setImageBitmap(previewCard)
            exported = null
        }

        val previewFrame = android.widget.FrameLayout(activity).apply {
            background = Theme.rounded(colors.surfaceAlt, dp(18).toFloat(), colors.divider)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(preview, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
        column.addView(previewFrame, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ).apply { bottomMargin = dp(12) })

        Artwork.load(activity, track, 512) { bitmap ->
            artwork = bitmap
            repaint()
        }
        repaint()

        // Style chips.
        val styleRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        QuoteCardRenderer.Style.entries.forEach { style ->
            val chip = Sheets.pill(activity, style.label, style == options.style) { view ->
                options = options.copy(style = style)
                styleRow.children().forEachIndexed { index, child ->
                    val selected = QuoteCardRenderer.Style.entries[index] == style
                    child.background = Theme.rounded(
                        if (selected) colors.accent else colors.surfaceAlt,
                        dp(999).toFloat(),
                        if (selected) null else colors.divider
                    )
                    (child as? TextView)?.setTextColor(if (selected) colors.background else colors.textPrimary)
                }
                repaint()
            }
            val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            params.marginEnd = dp(8)
            styleRow.addView(chip, params)
        }
        column.addView(styleRow)

        // Font size.
        column.addView(sliderRow(activity, "Size", 60, 160, 100, ::dp) { value ->
            options = options.copy(textScale = value / 100f)
            repaint()
        })

        // Alignment + progress line.
        val toggles = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        toggles.addView(Sheets.pill(activity, "Centred", true) {
            options = options.copy(centred = !options.centred)
            (it as TextView).text = if (options.centred) "Centred" else "Left"
            repaint()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })
        toggles.addView(Sheets.pill(activity, "Add progress bar", true) {
            options = options.copy(showProgress = !options.showProgress)
            (it as TextView).text = if (options.showProgress) "Add progress bar" else "No progress bar"
            repaint()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(toggles, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        // Story chrome: neon underline, sparkles, top handle + CTA, and a hook word.
        val chrome = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        fun repaintChrome() {
            chrome.children().forEachIndexed { index, child ->
                val on = when (index) {
                    0 -> options.underline
                    1 -> options.sparkles
                    else -> options.frame
                }
                val label = when (index) {
                    0 -> "Neon underline"
                    1 -> "Sparkles"
                    else -> "Story frame"
                }
                child.background = Theme.rounded(
                    if (on) colors.accent else colors.surfaceAlt,
                    dp(999).toFloat(),
                    if (on) null else colors.divider
                )
                (child as? TextView)?.setTextColor(if (on) colors.background else colors.textPrimary)
                (child as? TextView)?.text = (if (on) "✓ " else "") + label
            }
        }
        listOf("Neon underline", "Sparkles", "Story frame").forEachIndexed { index, label ->
            val chip = Sheets.pill(activity, label, true) {
                options = when (index) {
                    0 -> options.copy(underline = !options.underline)
                    1 -> options.copy(sparkles = !options.sparkles)
                    else -> options.copy(frame = !options.frame)
                }
                repaintChrome()
                repaint()
            }
            chrome.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index < 2) marginEnd = dp(8)
            })
        }
        column.addView(chrome, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        repaintChrome()

        // Hook word: lifted out of the line in the accent colour.
        val hook = EditText(activity).apply {
            hint = "Hook word to highlight (optional)"
            setSingleLine(true)
            textSize = 13f
            setTextColor(colors.textPrimary)
            setHintTextColor(colors.textSecondary)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = Theme.rounded(colors.surfaceAlt, dp(14).toFloat(), colors.divider)
            setText(options.highlightWord.orEmpty())
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    options = options.copy(highlightWord = s?.toString()?.takeIf { it.isNotBlank() })
                    repaint()
                }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
        }
        column.addView(hook, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        // Share.
        val share = TextView(activity).apply {
            text = "Share card"
            gravity = Gravity.CENTER
            textSize = 15f
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setTextColor(colors.background)
            background = Theme.rounded(colors.accent, dp(999).toFloat())
            setPadding(0, dp(14), 0, dp(14))
            setOnClickListener { shareCard(activity, lines, track, artwork, options, colors.accent) }
        }
        column.addView(share, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })

        Sheets.show(activity, column, 0.94f)
    }

    /**
     * "One-tap": renders the card with the story defaults and opens the share sheet
     * directly, without the studio. The sheet's own Share button uses the same path.
     */
    fun shareNow(activity: Activity, lines: List<String>, track: Track?, hookWord: String? = null) {
        val colors = Theme.colors(activity)
        val options = QuoteCardRenderer.Options(highlightWord = hookWord)
        Artwork.load(activity, track, 512) { artwork ->
            shareCard(activity, lines, track, artwork, options, colors.accent)
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun sliderRow(
        activity: Activity,
        label: String,
        min: Int,
        max: Int,
        start: Int,
        dp: (Int) -> Int,
        onChange: (Int) -> Unit
    ): View {
        val colors = Theme.colors(activity)
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(2))
        }
        row.addView(TextView(activity).apply {
            text = label
            setTextColor(colors.textSecondary)
            textSize = 12.5f
            setPadding(0, 0, dp(10), 0)
        })
        row.addView(SeekBar(activity).apply {
            this.max = max - min
            progress = start - min
            progressTintList = android.content.res.ColorStateList.valueOf(colors.accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(colors.accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(colors.divider)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser) onChange(value + min)
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun LinearLayout.children(): List<View> =
        (0 until childCount).map { getChildAt(it) }

    /**
     * Renders at full 1080×1920, writes to the app cache and hands the file to
     * the system share sheet via a FileProvider URI.
     */
    private fun shareCard(
        activity: Activity,
        lines: List<String>,
        track: Track?,
        artwork: Bitmap?,
        options: QuoteCardRenderer.Options,
        accent: Int
    ) {
        val bitmap = runCatching {
            QuoteCardRenderer.drawToBitmap(
                EXPORT_WIDTH, EXPORT_HEIGHT, lines, track, artwork, options, accent
            )
        }.getOrNull()
        if (bitmap == null) {
            Toast.makeText(activity, "Could not render the card", Toast.LENGTH_SHORT).show()
            return
        }
        val bytes = runCatching {
            java.io.ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray()
            }
        }.getOrNull()
        val uri: Uri? = bytes?.let {
            QuoteFileProvider.uriFor(activity, "lyrics-sync-${System.currentTimeMillis()}.png", it)
        }
        if (uri == null) {
            Toast.makeText(activity, "Could not save the card", Toast.LENGTH_SHORT).show()
            return
        }

        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            activity.startActivity(Intent.createChooser(send, "Share your lyric card"))
        }.onFailure {
            Toast.makeText(activity, "No app can share images", Toast.LENGTH_SHORT).show()
        }
    }
}
