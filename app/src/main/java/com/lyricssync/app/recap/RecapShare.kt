package com.lyricssync.app.recap

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.quote.QuoteFileProvider
import com.lyricssync.app.ui.Motion
import com.lyricssync.app.ui.Theme
import kotlin.math.roundToInt

/**
 * The share sheet behind the recap's share button: **text, image or PDF**.
 *
 * Why three:
 *  - **Text** is what you paste into a chat; it survives every app and stays
 *    searchable.
 *  - **Image** is what you post; a picture of the recap is legible at a glance and
 *    renders anywhere, including apps that drop attachments.
 *  - **PDF** is what you keep; it stays sharp when zoomed and prints sanely, which a
 *    bitmap of the same screen does not.
 *
 * Drawn in-app rather than as an `AlertDialog` so it inherits the woodwork of the
 * rest of the app (theme colours, spring feedback) and so the buttons can animate.
 * The PDF is written by hand — a page object, a content stream and an xref table —
 * because this project has no PDF library and pulling one in is not an option.
 */
object RecapShare {

    /** Where the sheet writes its temporary exports. */
    private const val EXPORT_DIR = "quotes"

    fun show(activity: Activity) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val scrim = View(activity).apply { setBackgroundColor(0x99000000.toInt()) }
        val root = android.widget.FrameLayout(activity).apply {
            addView(scrim, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }

        val sheet = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(24))
            background = Theme.roundedTop(colors.surface, dp(26).toFloat(), colors.divider)
            elevation = dp(16).toFloat()
        }

        sheet.addView(TextView(activity).apply {
            text = "Share your listening"
            textSize = 17f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(colors.textPrimary)
        })
        sheet.addView(TextView(activity).apply {
            text = "Pick a format. Nothing leaves the device until you choose an app."
            textSize = 12f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(6), 0, dp(14))
        })

        // One row of three big tiles: a glyph, a label, and a caption each.
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val tiles = listOf(
            Triple("Aa", "Text", "Paste it anywhere"),
            Triple("\u25A3", "Image", "A square summary card"),
            Triple("\u2630", "PDF", "Sharp at any zoom")
        )
        val tileViews = ArrayList<View>()
        tiles.forEachIndexed { index, (glyph, label, caption) ->
            val tile = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(16), dp(8), dp(14))
                background = Theme.rounded(colors.surfaceAlt, dp(18).toFloat(), colors.divider)
                isClickable = true
                contentDescription = "Share as $label"
                setOnClickListener {
                    Motion.pop(it, 0.94f)
                    close(activity, root, sheet) {
                        when (index) {
                            0 -> shareText(activity)
                            1 -> shareImage(activity)
                            else -> sharePdf(activity)
                        }
                    }
                }
            }
            tile.addView(TextView(activity).apply {
                text = glyph
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(colors.accent)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            tile.addView(TextView(activity).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(colors.textPrimary)
                setPadding(0, dp(8), 0, dp(2))
            })
            tile.addView(TextView(activity).apply {
                text = caption
                textSize = 10.5f
                gravity = Gravity.CENTER
                setTextColor(colors.textSecondary)
                maxLines = 2
            })
            row.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = if (index < 2) dp(8) else 0
            })
            tileViews.add(tile)
        }
        sheet.addView(row)

        root.addView(sheet, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.BOTTOM })

        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        content.addView(root, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // Sheet rises, scrim fades, tiles cascade in behind it.
        sheet.translationY = dp(320).toFloat()
        sheet.animate().translationY(0f).setDuration(280L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f)).start()
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(200L).start()
        tileViews.forEachIndexed { index, tile ->
            tile.alpha = 0f
            tile.translationY = dp(14).toFloat()
            tile.animate().alpha(1f).translationY(0f)
                .setStartDelay(90L + index * 60L)
                .setDuration(260L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.7f))
                .start()
        }
        scrim.setOnClickListener { close(activity, root, sheet) {} }
    }

    /** Slides the sheet away, then runs [after] so the chooser opens over a clean screen. */
    private fun close(activity: Activity, root: View, sheet: View, after: () -> Unit) {
        sheet.animate().translationY(sheet.height.toFloat()).setDuration(160L).start()
        root.animate().alpha(0f).setDuration(160L)
            .withEndAction {
                (root.parent as? ViewGroup)?.removeView(root)
                after()
            }
            .start()
    }

    // ------------------------------------------------------------------ formats

    private fun recap(activity: Activity): Recap {
        val prefs = com.lyricssync.app.storage.Prefs(activity)
        val library = runCatching {
            com.lyricssync.app.media.MediaRepository(activity).loadLibrary()
        }.getOrDefault(emptyList())
        val store = com.lyricssync.app.LyricsStore.library(activity.filesDir)
        return RecapBuilder.build(
            prefs,
            com.lyricssync.app.player.ReplayHeatmap(activity),
            library
        ) { track ->
            val id = "track-" + track.uri.hashCode().toUInt().toString(16)
            store.song(id)?.let { com.lyricssync.app.lrc.Lrc.parse(it.lrc).sorted().lines } ?: emptyList()
        }
    }

    private fun shareText(activity: Activity) {
        val text = RecapText.format(recap(activity))
        send(activity, "text/plain", null, "My listening", text)
    }

    /**
     * Renders the recap into a square card.
     *
     * Deliberately not a screenshot: a screen capture carries the status bar, the
     * scroll position and whatever the theme happened to be. This draws the same
     * numbers into a fixed frame that reads at any size.
     */
    private fun shareImage(activity: Activity) {
        val data = recap(activity)
        val size = 1080
        val bitmap = runCatching { renderCard(activity, data, size) }.getOrNull()
        if (bitmap == null) {
            Toast.makeText(activity, "Could not draw the card", Toast.LENGTH_SHORT).show()
            return
        }
        val bytes = runCatching {
            java.io.ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray()
            }
        }.getOrNull()
        val uri = bytes?.let {
            QuoteFileProvider.uriFor(activity, "listening-${System.currentTimeMillis()}.png", it)
        }
        if (uri == null) {
            Toast.makeText(activity, "Could not save the card", Toast.LENGTH_SHORT).show()
            return
        }
        send(activity, "image/png", uri, "My listening", null)
        bitmap.recycle()
    }

    /** Same card, wrapped in a one-page PDF, so it stays sharp when zoomed. */
    private fun sharePdf(activity: Activity) {
        val data = recap(activity)
        val bitmap = runCatching { renderCard(activity, data, PDF_DPI * 4) }.getOrNull()
        if (bitmap == null) {
            Toast.makeText(activity, "Could not draw the card", Toast.LENGTH_SHORT).show()
            return
        }
        val bytes = runCatching { PdfPage.write(bitmap, activity, data) }.getOrNull()
        bitmap.recycle()
        if (bytes == null) {
            Toast.makeText(activity, "Could not build the PDF", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = QuoteFileProvider.uriFor(activity, "listening-${System.currentTimeMillis()}.pdf", bytes)
        if (uri == null) {
            Toast.makeText(activity, "Could not save the PDF", Toast.LENGTH_SHORT).show()
            return
        }
        send(activity, "application/pdf", uri, "My listening (PDF)", null)
    }

    /**
     * Sends one attachment, or plain text when [stream] is null.
     *
     * `FLAG_GRANT_READ_URI_PERMISSION` matters: without it the receiving app gets a
     * URI it is not allowed to open, and the share silently arrives empty.
     */
    private fun send(activity: Activity, mime: String, stream: Uri?, subject: String, text: String?) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_SUBJECT, subject)
            if (stream != null) {
                putExtra(Intent.EXTRA_STREAM, stream)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (text != null) putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { activity.startActivity(Intent.createChooser(intent, "Share your listening")) }
            .onFailure { Toast.makeText(activity, "No app can receive that", Toast.LENGTH_SHORT).show() }
    }

    // ------------------------------------------------------------------- drawing

    /** Paints the recap onto a square card. Shared by the image and PDF paths. */
    private fun renderCard(activity: Activity, data: Recap, size: Int): Bitmap {
        val colors = Theme.colors(activity)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val scale = size / 1080f

        // Background: the app's own surface, with a soft accent bloom at the top.
        paint.color = colors.background
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        paint.shader = android.graphics.RadialGradient(
            size * 0.16f, 0f, size * 0.85f,
            Theme.withAlpha(colors.accent, 0x3A), Color.TRANSPARENT,
            android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, size.toFloat(), size * 0.7f, paint)
        paint.shader = null

        val left = 76f * scale
        var y = 150f * scale

        paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        paint.textSize = 34f * scale
        paint.color = colors.textSecondary
        canvas.drawText("MY LISTENING", left, y, paint)

        y += 110f * scale
        paint.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        paint.textSize = 150f * scale
        paint.color = colors.accent
        canvas.drawText(data.totalPlays.toString(), left, y, paint)

        y += 56f * scale
        paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        paint.textSize = 34f * scale
        paint.color = colors.textSecondary
        canvas.drawText(
            "plays across ${data.songsPlayed} song${if (data.songsPlayed == 1) "" else "s"}",
            left, y, paint
        )

        y += 84f * scale
        data.topArtist?.let { artist ->
            paint.textSize = 40f * scale
            paint.color = colors.textPrimary
            paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val label = "Most played artist: $artist"
            canvas.drawText(ellipsize(label, paint, size - left * 2), left, y, paint)
            y += 62f * scale
        }

        // Top three, each with a bar drawn from its own share of the maximum.
        if (data.topSongs.isNotEmpty()) {
            paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            paint.textSize = 28f * scale
            paint.color = colors.textSecondary
            canvas.drawText("MOST PLAYED", left, y, paint)
            y += 46f * scale
            val max = data.topSongs.maxOf { it.plays }.coerceAtLeast(1)
            val barHeight = 14f * scale
            data.topSongs.take(3).forEach { song ->
                paint.textSize = 33f * scale
                paint.color = colors.textPrimary
                val title = ellipsize(song.track.title, paint, size - left * 2 - 110f * scale)
                canvas.drawText(title, left, y, paint)
                paint.textSize = 26f * scale
                paint.color = colors.textSecondary
                canvas.drawText("${song.plays}", size - left - 30f * scale, y, paint)
                y += 26f * scale
                paint.color = Theme.withAlpha(colors.textPrimary, 0x1E)
                canvas.drawRoundRect(
                    RectF(left, y, size - left, y + barHeight),
                    barHeight / 2f, barHeight / 2f, paint
                )
                paint.color = colors.accent
                val width = (size - left * 2) * (song.plays.toFloat() / max)
                canvas.drawRoundRect(
                    RectF(left, y, left + width.coerceAtLeast(barHeight), y + barHeight),
                    barHeight / 2f, barHeight / 2f, paint
                )
                y += 76f * scale
            }
        }

        // The favourite line, quoted, in the lower third.
        data.favouriteLine?.let { line ->
            paint.typeface = Typeface.create("sans-serif", Typeface.ITALIC)
            paint.textSize = 38f * scale
            paint.color = colors.textPrimary
            var lineY = size - 260f * scale
            wrapped("\u201C${line.text}\u201D", paint, size - left * 2).take(2).forEach { row ->
                canvas.drawText(row, left, lineY, paint)
                lineY += 50f * scale
            }
            paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            paint.textSize = 27f * scale
            paint.color = colors.textSecondary
            canvas.drawText("— ${line.song.track.title}", left, lineY + 18f * scale, paint)
        }

        // Footer: coverage, so the card states something the numbers do not.
        paint.textSize = 26f * scale
        paint.color = Theme.withAlpha(colors.textSecondary, 0xC0)
        canvas.drawText(
            "${(data.libraryCoverage * 100).roundToInt()}% of the library played · Lyrics Sync",
            left, size - 72f * scale, paint
        )
        return bitmap
    }

    private fun wrapped(text: String, paint: Paint, maxWidth: Float): List<String> {
        val words = text.split(' ')
        val rows = ArrayList<String>()
        var current = StringBuilder()
        words.forEach { word ->
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current = StringBuilder(candidate)
            } else {
                if (current.isNotEmpty()) rows.add(current.toString())
                current = StringBuilder(word)
            }
        }
        if (current.isNotEmpty()) rows.add(current.toString())
        return rows
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var cut = text
        while (cut.length > 4 && paint.measureText("$cut…") > maxWidth) {
            cut = cut.substring(0, cut.length - 1)
        }
        return "$cut…"
    }

    /** Logical DPI of the rendered page; 4× gives a card that stays sharp zoomed. */
    private const val PDF_DPI = 1080
}
