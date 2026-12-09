package com.lyricssync.app.recap

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lyricssync.app.LyricsStore
import com.lyricssync.app.R
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.ReplayHeatmap
import com.lyricssync.app.storage.Prefs
import com.lyricssync.app.ui.Artwork
import com.lyricssync.app.ui.Motion
import com.lyricssync.app.ui.Theme
import com.lyricssync.app.lrc.Lrc
import kotlin.math.roundToInt

/**
 * "Your listening" — the recap.
 *
 * Everything on this screen comes from what the app already recorded: play counts,
 * the recently-played list, and each song's replay heatmap. It is not a mock-up of a
 * streaming service's year-in-review; it is the actual history on this device.
 *
 * Three pieces of motion carry it, in the order you read:
 *
 *  1. **Numbers count up** rather than appearing — the total rolls from 0 so the
 *     figure feels earned.
 *  2. **Cards rise in sequence** as the page is drawn, like a receipt printing.
 *  3. **The chart grows from the baseline** with each bar springing a few ms after
 *     its neighbour, so the shape of the history is drawn rather than flashed.
 */
class RecapActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var colors: Theme.Colors
    private lateinit var recap: Recap
    private lateinit var root: LinearLayout

    /** Reveal order for the cards, used by the entrance cascade. */
    private val cards = ArrayList<View>()

    private var renderedOnce = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        colors = Theme.colors(this)
        setContentView(buildRoot())
        Theme.apply(this)
        Theme.watch(this)
        renderNow()
    }

    // ------------------------------------------------------------------ shell

    private fun buildRoot(): View {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(8), dp(4))
        }
        bar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(colors.textPrimary)
            background = null
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "Back"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        bar.addView(TextView(this).apply {
            text = "Your listening"
            textSize = 21f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(colors.textPrimary)
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_lyrics)
            setColorFilter(colors.textPrimary)
            background = null
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "Share"
            setOnClickListener { shareRecap() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        root.addView(bar)
        return root
    }

    // ----------------------------------------------------------------- render

    private fun renderNow() {
        val library = runCatching { MediaRepository(this).loadLibrary() }.getOrDefault(emptyList())
        val store = LyricsStore.library(filesDir)
        val heatmap = ReplayHeatmap(this)
        recap = RecapBuilder.build(prefs, heatmap, library) { track ->
            val id = "track-" + track.uri.hashCode().toUInt().toString(16)
            store.song(id)?.let { Lrc.parse(it.lrc).sorted().lines } ?: emptyList()
        }

        // A re-render replaces the old page instead of stacking a second one.
        for (index in root.childCount - 1 downTo 1) {
            if (root.getChildAt(index) is ScrollView) root.removeViewAt(index)
        }
        val scroll = ScrollView(this).apply { clipToPadding = false }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(40))
        }

        if (!RecapBuilder.hasEnough(recap)) {
            column.addView(notEnoughYet())
            scroll.addView(column)
            root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            return
        }

        // 1. Headline: plays, counted up.
        column.addView(headline())
        column.addView(gap(18))

        // 2. Top artist + coverage.
        if (recap.topArtist != null) {
            column.addView(artistCard(recap.topArtist!!, recap.topArtistPlays))
            column.addView(gap(12))
        }

        // 3. The five most played, as a real bar chart.
        if (recap.topSongs.isNotEmpty()) {
            column.addView(sectionLabel("Most played"))
            column.addView(topSongsCard())
            column.addView(gap(12))
        }

        // 4. The line you keep going back to.
        recap.favouriteLine?.let { line ->
            column.addView(sectionLabel("The line you replay"))
            column.addView(lineCard(line))
            column.addView(gap(12))
        }

        // 5. Honest footnote.
        column.addView(TextView(this).apply {
            text = "Counted on this device only. Nothing is uploaded, and nothing here " +
                "is estimated — if you have not played it, it is not in the numbers."
            textSize = 11f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(10), 0, 0)
            alpha = 0.8f
        })

        scroll.addView(column)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        cascade()
    }

    /** Cards rise in one after another, 70 ms apart. */
    private fun cascade() {
        cards.forEachIndexed { index, view ->
            view.alpha = 0f
            view.translationY = dp(18).toFloat()
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(index * 70L)
                .setDuration(320L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.7f))
                .start()
        }
    }

    // ------------------------------------------------------------------ cards

    private fun headline(): View = card {
        val big = TextView(this@RecapActivity).apply {
            text = "0"
            textSize = 52f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(colors.accent)
        }
        addView(big)
        addView(TextView(this@RecapActivity).apply {
            text = if (recap.songsPlayed == 1) "play recorded across 1 song"
            else "plays recorded across ${recap.songsPlayed} songs"
            textSize = 14f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(2), 0, 0)
        })
        // The number rolls rather than appearing.
        Motion.countTo(0f, recap.totalPlays.toFloat(), 900L, 260L) { value ->
            big.text = value.roundToInt().toString()
        }
    }

    private fun artistCard(artist: String, plays: Int): View = card {
        addView(TextView(this@RecapActivity).apply {
            text = "Most played artist"
            textSize = 12f
            setTextColor(colors.textSecondary)
        })
        addView(TextView(this@RecapActivity).apply {
            text = artist
            textSize = 24f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(colors.textPrimary)
            setPadding(0, dp(4), 0, 0)
        })
        addView(TextView(this@RecapActivity).apply {
            text = "$plays plays · ${(recap.libraryCoverage * 100).roundToInt()}% of your library played"
            textSize = 12f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(6), 0, 0)
        })
    }

    private fun topSongsCard(): View = card {
        val max = recap.topSongs.maxOf { it.plays }.coerceAtLeast(1)
        recap.topSongs.forEachIndexed { index, song ->
            val row = LinearLayout(this@RecapActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(9), 0, dp(9))
            }
            val art = ImageView(this@RecapActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = Theme.rounded(colors.surfaceAlt, dp(8).toFloat())
                clipToOutline = true
            }
            Artwork.load(this@RecapActivity, song.track, dp(40)) { bitmap ->
                if (bitmap != null) art.setImageBitmap(bitmap)
            }
            row.addView(art, LinearLayout.LayoutParams(dp(40), dp(40)))

            val names = LinearLayout(this@RecapActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, dp(10), 0)
            }
            names.addView(TextView(this@RecapActivity).apply {
                text = prefs.displayTitle(song.track.uri, song.track.title)
                textSize = 14f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(colors.textPrimary)
            })
            names.addView(TextView(this@RecapActivity).apply {
                text = "${song.track.subtitle} · ${song.plays} play${if (song.plays == 1) "" else "s"}"
                textSize = 11.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(colors.textSecondary)
            })
            row.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            // A bar that grows to its share, springing slightly after its neighbour.
            val bar = BarView(this@RecapActivity).apply {
                accentColor = colors.accent
                trackColor = Theme.withAlpha(colors.textPrimary, 0x14)
                fraction = song.plays.toFloat() / max
                fill(startDelayMs = 180L + index * 90L)
            }
            row.addView(bar, LinearLayout.LayoutParams(dp(72), dp(6)))
            addView(row)
        }
    }

    private fun lineCard(line: FavouriteLine): View = card {
        addView(TextView(this@RecapActivity).apply {
            text = "\u201C${line.text}\u201D"
            textSize = 19f
            typeface = Typeface.create("sans-serif", Typeface.ITALIC)
            setTextColor(colors.textPrimary)
            setLineSpacing(dp(3).toFloat(), 1f)
        })
        addView(TextView(this@RecapActivity).apply {
            text = "${line.song.track.title} · replayed ${line.hits} times there"
            textSize = 12f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(10), 0, 0)
        })
    }

    private fun notEnoughYet(): View = card {
        addView(TextView(this@RecapActivity).apply {
            text = "Not much to recap yet"
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(colors.textPrimary)
        })
        addView(TextView(this@RecapActivity).apply {
            text = "Play ${RecapBuilder.MIN_PLAYS - recap.totalPlays} more songs and this page " +
                "fills in with your most played artists, songs and the exact line you keep " +
                "going back to."
            textSize = 13f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(8), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        })
    }

    // -------------------------------------------------------------- share

    /**
     * Shares the recap as plain text.
     *
     * Text, not an image: an image would need a FileProvider and a second layout to
     * keep in sync with this screen, and every messaging app renders a clean text
     * summary well. The numbers are the point, not the typography.
     */
    private fun shareRecap() {
        val text = RecapText.format(recap)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "My listening")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { startActivity(Intent.createChooser(intent, "Share your listening")) }
            .onFailure { }
    }

    // ------------------------------------------------------------------ utils

    private fun sectionLabel(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(colors.accentAlt)
        setPadding(dp(2), dp(14), 0, dp(8))
        cards.add(this)
    }

    /** Builds a rounded card, registers it for the cascade, and returns it. */
    private fun card(content: LinearLayout.() -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(18))
            background = Theme.rounded(colors.surface, dp(20).toFloat(), colors.divider)
            content()
            cards.add(this)
        }

    private fun gap(height: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(height))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------ fragment glue

    /**
     * Re-renders when the screen comes back to the front (a play may have happened
     * in another screen since), but not on the very first show: onCreate already
     * built it and a second pass would replay the whole cascade.
     */
    override fun onResume() {
        super.onResume()
        if (!renderedOnce) {
            renderedOnce = true
            return
        }
        cards.clear()
        renderNow()
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, RecapActivity::class.java)
    }
}

/**
 * A single horizontal bar that grows from zero to [fraction] of its width.
 *
 * Drawn rather than assembled from views because a view-based bar would need its
 * own layout pass per frame; this one is a rect and a rounded track.
 */
class BarView(context: Context) : View(context) {

    var accentColor: Int = 0xFFFF5C8A.toInt()
    var trackColor: Int = 0x33FFFFFF
    var fraction: Float = 0f

    private var shown = 0f
    private var animator: android.animation.ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun fill(startDelayMs: Long = 0L) {
        animator?.cancel()
        animator = android.animation.ValueAnimator.ofFloat(0f, fraction.coerceIn(0f, 1f)).apply {
            startDelay = startDelayMs
            duration = 520L
            interpolator = android.view.animation.OvershootInterpolator(1.1f)
            addUpdateListener {
                shown = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val radius = height / 2f
        paint.color = trackColor
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
        if (shown <= 0f) return
        paint.color = accentColor
        canvas.drawRoundRect(0f, 0f, (width * shown).coerceAtLeast(radius), height.toFloat(), radius, radius, paint)
    }
}
