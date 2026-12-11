package com.lyricssync.app.ui

import android.app.Activity
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lyricssync.app.media.Track
import com.lyricssync.app.recs.Recommendations
import com.lyricssync.app.storage.Prefs

/**
 * Recommendations, as a full-height sheet over the library.
 *
 * Three shelves, because they answer three different questions — what you are playing
 * now, what resembles it, and which artists earned your attention. The ranking lives in
 * [Recommendations]; this file only draws it.
 *
 * No artwork per row is loaded until it scrolls in: a shelf of forty covers would
 * otherwise open forty decodes on the main thread the moment the sheet appears.
 */
object RecommendationsSheet {

    fun show(
        activity: Activity,
        library: List<Track>,
        prefs: Prefs,
        onPlayFrom: (List<Track>, Int) -> Unit
    ) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val signals = Recommendations.signals(
            log = prefs.playLog(),
            bookmarks = prefs.bookmarks(),
            recentlyPlayed = prefs.recentlyPlayedUri(),
            nowMs = System.currentTimeMillis()
        )
        val trending = Recommendations.trending(library, signals)
        val forYou = Recommendations.forYou(library, signals)
        val artists = Recommendations.likedArtists(library, signals)

        val root = FrameLayout(activity).apply {
            setBackgroundColor(0xE60A0D12.toInt())
            alpha = 0f
        }

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = Theme.glass(
                colors.surface,
                alpha = 0x66,
                strokeColor = Theme.withAlpha(colors.textPrimary, 0x22),
                radiusDp = 26f
            )
            setPadding(0, dp(20), 0, 0)
            elevation = 26f * density
        }

        // --- header
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), 0, dp(14), dp(10))
        }
        val titles = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        titles.addView(TextView(activity).apply {
            text = "For you"
            textSize = 21f
            setTextColor(colors.textPrimary)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        titles.addView(TextView(activity).apply {
            text = "From the music already on this device — nothing is sent anywhere"
            textSize = 12f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(2), 0, 0)
        })
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = TextView(activity).apply {
            text = "Close"
            textSize = 13f
            setTextColor(colors.accent)
            setPadding(dp(12), dp(10), dp(8), dp(10))
            setOnClickListener { dismiss(root) }
        }
        header.addView(close)
        card.addView(header)

        val scroller = ScrollView(activity).apply { isVerticalScrollBarEnabled = false }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(22))
        }
        scroller.addView(body)
        card.addView(scroller, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // --- shelves
        body.addView(sectionTitle(activity, colors, trending.title, trending.caption, { v -> dp(v) }))
        if (trending.tracks.isEmpty()) {
            body.addView(emptyHint(activity, colors, "Play a few songs — the shelf is what you repeat.", { v -> dp(v) }))
        } else {
            body.addView(trackList(activity, colors, trending.tracks, prefs, { v -> dp(v) }) { index ->
                dismiss(root) { onPlayFrom(trending.tracks, index) }
            })
        }

        body.addView(sectionTitle(activity, colors, forYou.title, forYou.caption, { v -> dp(v) }))
        if (forYou.tracks.isEmpty()) {
            body.addView(emptyHint(activity, colors, "Nothing new to suggest yet.", { v -> dp(v) }))
        } else {
            body.addView(trackList(activity, colors, forYou.tracks, prefs, { v -> dp(v) }) { index ->
                dismiss(root) { onPlayFrom(forYou.tracks, index) }
            })
        }

        body.addView(sectionTitle(activity, colors, "Your artists", "Liked first, then the ones you play most", { v -> dp(v) }))
        if (artists.isEmpty()) {
            body.addView(emptyHint(activity, colors, "Like a song (long-press → Add to favorites) and its artist appears here.", { v -> dp(v) }))
        } else {
            artists.forEach { artist ->
                body.addView(artistRow(activity, colors, artist, prefs, { v -> dp(v) }) {
                    dismiss(root) { onPlayFrom(artist.tracks, 0) }
                })
            }
        }

        root.setOnClickListener { dismiss(root) }
        // The card is the thing you interact with; a tap inside must not close it.
        card.isClickable = true

        root.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ).apply { setMargins(dp(10), dp(28), dp(10), dp(10)) })
        card.translationY = dp(40).toFloat()
        card.alpha = 0.4f

        val content = activity.findViewById<View>(android.R.id.content) as? ViewGroup ?: return
        content.addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.animate().alpha(1f).setDuration(170L).start()
        card.animate().translationY(0f).alpha(1f).setDuration(340L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.7f)).start()
    }

    private fun dismiss(root: View, then: () -> Unit = {}) {
        root.animate().alpha(0f).setDuration(150L).withEndAction {
            (root.parent as? ViewGroup)?.removeView(root)
            then()
        }.start()
    }

    // ------------------------------------------------------------------ pieces

    private fun sectionTitle(
        activity: Activity,
        colors: Theme.Colors,
        title: String,
        caption: String,
        dp: (Int) -> Int
    ): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(22), dp(16), dp(22), dp(6))
        addView(TextView(activity).apply {
            text = title
            textSize = 16f
            setTextColor(colors.textPrimary)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        addView(TextView(activity).apply {
            text = caption
            textSize = 12f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(2), 0, 0)
        })
    }

    private fun emptyHint(
        activity: Activity,
        colors: Theme.Colors,
        text: String,
        dp: (Int) -> Int
    ): View = TextView(activity).apply {
        this.text = text
        textSize = 13f
        setTextColor(colors.textSecondary)
        setPadding(dp(22), dp(2), dp(22), dp(8))
    }

    /**
     * A compact song list: cover, title, artist, play count. Rows are 56 dp so seven
     * fit on a phone screen — a recommendation shelf you have to scroll to read is a
     * list, not a suggestion.
     */
    private fun trackList(
        activity: Activity,
        colors: Theme.Colors,
        tracks: List<Track>,
        prefs: Prefs,
        dp: (Int) -> Int,
        onPick: (Int) -> Unit
    ): View {
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val plays = prefs.playCounts()
        tracks.forEachIndexed { index, track ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(22), dp(7), dp(22), dp(7))
                isClickable = true
                setOnClickListener {
                    Motion.pop(it, 0.985f)
                    onPick(index)
                }
            }
            val art = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = Theme.rounded(colors.surfaceAlt, dp(9).toFloat())
                clipToOutline = true
            }
            Artwork.load(activity, track, dp(44)) { bitmap ->
                if (bitmap != null) art.setImageBitmap(bitmap)
            }
            row.addView(art, LinearLayout.LayoutParams(dp(44), dp(44)))

            val textColumn = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, dp(8), 0)
            }
            textColumn.addView(TextView(activity).apply {
                text = track.title
                textSize = 14f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(colors.textPrimary)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            textColumn.addView(TextView(activity).apply {
                text = track.artist
                textSize = 12f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(colors.textSecondary)
            })
            row.addView(textColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val count = plays[track.uri] ?: 0
            if (count > 0) {
                row.addView(TextView(activity).apply {
                    this.text = if (count == 1) "1 play" else "$count plays"
                    textSize = 11f
                    setTextColor(Theme.withAlpha(colors.accent, 0xCC))
                })
            }
            column.addView(row)
            // Stagger in, so the shelf assembles instead of appearing.
            row.alpha = 0f
            row.translationY = dp(8).toFloat()
            row.animate().alpha(1f).translationY(0f)
                .setStartDelay(40L + index * 22L)
                .setDuration(240L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f))
                .start()
        }
        return column
    }

    /** One artist: round cover, name, why they are here, and how many songs. */
    private fun artistRow(
        activity: Activity,
        colors: Theme.Colors,
        artist: Recommendations.LikedArtist,
        prefs: Prefs,
        dp: (Int) -> Int,
        onPick: () -> Unit
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(8))
            isClickable = true
            setOnClickListener {
                Motion.pop(it, 0.985f)
                onPick()
            }
        }
        val art = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = Theme.rounded(colors.surfaceAlt, dp(22).toFloat())
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        }
        artist.tracks.firstOrNull()?.let { track ->
            Artwork.load(activity, track, dp(44)) { bitmap -> if (bitmap != null) art.setImageBitmap(bitmap) }
        }
        row.addView(art, LinearLayout.LayoutParams(dp(44), dp(44)))

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        column.addView(TextView(activity).apply {
            text = artist.name
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(colors.textPrimary)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        val why = when {
            artist.bookmarked -> "Liked · ${artist.tracks.size} songs"
            artist.plays > 0 -> "${artist.plays} plays · ${artist.tracks.size} songs"
            else -> "${artist.tracks.size} songs"
        }
        column.addView(TextView(activity).apply {
            text = why
            textSize = 12f
            setTextColor(colors.textSecondary)
        })
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        row.addView(TextView(activity).apply {
            text = "▶"
            textSize = 13f
            setTextColor(colors.accent)
            setPadding(dp(6), dp(8), 0, dp(8))
        })
        return row
    }
}
