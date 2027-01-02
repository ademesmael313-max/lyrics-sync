package com.lyricssync.app.ui

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.lyricssync.app.media.MediaRowMapper
import com.lyricssync.app.media.TagSplit
import com.lyricssync.app.media.Track
import kotlin.math.max

/** Grouping helpers shared by the Albums / Artists / Folders tabs. */
object Grouping {

    data class Group(val name: String, val tracks: List<Track>, val art: Track?)

    fun albums(tracks: List<Track>): List<Group> =
        tracks.groupBy { it.albumId to it.album }
            .map { (key, list) ->
                Group(
                    name = key.second,
                    tracks = list.sortedWith(compareBy({ it.trackNumber }, { it.title })),
                    art = list.firstOrNull { it.albumId > 0 } ?: list.firstOrNull()
                )
            }
            .sortedBy { it.name.lowercase() }

    /**
     * Artists, one row per artist.
     *
     * A song tagged `Drake feat. Rihanna` used to appear under a single artist called
     * literally that — a name nobody has ever searched for. With splitting on, the
     * song appears under both Drake and Rihanna, which is what "multi artists" means:
     * one file, several artist pages. [TagSplit] keeps the false positives out
     * (`Simon & Garfunkel` stays one artist by default).
     *
     * Splitting uses the user's own separator set, so turning a separator off in
     * Settings puts the field back in one piece everywhere at once.
     */
    fun artists(tracks: List<Track>, rules: TagSplit.Rules = TagSplit.Rules.DEFAULT): List<Group> {
        val buckets = LinkedHashMap<String, MutableList<Track>>()
        for (track in tracks) {
            val names = TagSplit.split(track.artist, rules).ifEmpty { listOf(track.subtitle) }
            for (name in names) {
                buckets.getOrPut(name) { ArrayList() }.add(track)
            }
        }
        return buckets.map { (name, list) ->
            Group(name, list.sortedBy { it.title.lowercase() }, list.firstOrNull { it.albumId > 0 })
        }.sortedBy { it.name.lowercase() }
    }

    fun folders(tracks: List<Track>): List<Group> =
        tracks.groupBy { it.folder.substringBeforeLast('/') }
            .map { (path, list) ->
                Group(
                    name = MediaRowMapper.folderName(path).ifBlank { "Storage" },
                    tracks = list.sortedWith(compareBy({ it.trackNumber }, { it.title })),
                    art = list.firstOrNull { it.albumId > 0 }
                )
            }
            .sortedBy { it.name.lowercase() }

    /**
     * Genres, from the file's own tags first.
     *
     * [tagged] maps a track URI to the genre the background [com.lyricssync.app.media.TagIndex]
     * pass read out of the file. When it has an entry, that is the truth and a song
     * can appear under several genres at once (`Rock; Alternative`). Only songs
     * whose file carried no genre at all fall back to the old name-guessing, which
     * stays because an untagged library still deserves a usable screen — but it is
     * now the exception, labelled as a guess, rather than the whole feature.
     */
    fun genres(
        context: android.content.Context,
        tracks: List<Track>,
        tagged: Map<String, String> = emptyMap(),
        rules: TagSplit.Rules = TagSplit.Rules.DEFAULT
    ): List<Group> {
        val buckets = LinkedHashMap<String, MutableList<Track>>()
        for (track in tracks) {
            val raw = tagged[track.uri]?.takeIf { it.isNotBlank() }
            val names = if (raw != null) {
                TagSplit.splitGenres(raw, rules)
            } else {
                // No tag in the file: use the name-based guess rather than dropping
                // the song out of the screen entirely.
                listOf(genreOf(track))
            }
            for (name in names.ifEmpty { listOf(GUESSED_GENRE) }) {
                buckets.getOrPut(name) { ArrayList() }.add(track)
            }
        }
        // "Other" at the end: it is the bucket for "nothing matched", not a genre.
        return buckets.map { (name, list) ->
            Group(name, list.sortedBy { it.title.lowercase() }, list.firstOrNull { it.albumId > 0 })
        }.sortedWith(compareBy({ it.name == GUESSED_GENRE }, { it.name.lowercase() }))
    }

    /** Name of the bucket for songs whose file carries no genre tag. */
    const val GUESSED_GENRE = "Unsorted"

    private fun genreOf(track: Track): String {
        val haystack = (track.album + " " + track.folder + " " + track.title).lowercase()
        return when {
            listOf("hip hop", "hip-hop", "rap", "trap").any { haystack.contains(it) } -> "Hip-hop"
            listOf("rock", "metal", "punk", "grunge").any { haystack.contains(it) } -> "Rock"
            listOf("jazz", "blues", "soul", "funk").any { haystack.contains(it) } -> "Jazz & soul"
            listOf("classical", "orchestra", "piano", "sonata").any { haystack.contains(it) } -> "Classical"
            listOf("edm", "house", "techno", "dance", "remix").any { haystack.contains(it) } -> "Electronic"
            listOf("amharic", "ethiop", "habesha", "tizita").any { haystack.contains(it) } -> "Ethiopian"
            listOf("pop", "single").any { haystack.contains(it) } -> "Pop"
            // Nothing in the names: not a genre, just "no genre tag in the file".
            else -> GUESSED_GENRE
        }
    }

    fun totalDuration(tracks: List<Track>): String {
        val seconds = tracks.sumOf { it.durationMs } / 1000
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        return if (hours > 0) "$hours h $minutes min" else "$minutes min"
    }
}

/** Screen scaffolding: a scrolling list plus an empty-state message. */
class ListScreen(context: Context) : FrameLayout(context) {

    val listView = ListView(context).apply {
        divider = null
        clipToPadding = false
        overScrollMode = View.OVER_SCROLL_NEVER
        setPadding(0, 4, 0, 24)
    }
    private val refreshIndicator = SlingshotRefreshIndicator(context)
    private var onRefresh: ((done: () -> Unit) -> Unit)? = null

    /** Optional drag host; returning true claims the event before pull-to-refresh. */
    var additionalTouchListener: ((View, MotionEvent) -> Boolean)? = null

    private val emptyView = TextView(context).apply {
        gravity = Gravity.CENTER
        setPadding(dp(32), dp(32), dp(32), dp(32))
        textSize = 14f
        visibility = View.GONE
    }

    init {
        addView(listView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(refreshIndicator, LayoutParams(LayoutParams.MATCH_PARENT, dp(104)).apply {
            gravity = Gravity.TOP
        })
        addView(emptyView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        emptyView.setTextColor(Theme.colors(context).textSecondary)
        installPullToRefresh()
    }

    /** Enables the elastic refresh gesture for library-backed screens. */
    fun setOnRefresh(listener: ((done: () -> Unit) -> Unit)?) {
        onRefresh = listener
    }

    /**
     * Intercept only a downward gesture that starts at the list's true top edge.
     * Ordinary scrolling, taps, long-presses, and horizontal movement stay owned by
     * ListView. Pull distance is damped like a spring, then slingshot on release.
     */
    private fun installPullToRefresh() {
        var startY = 0f
        var pulling = false
        var eligible = false
        var distance = 0f
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        val threshold = dp(74).toFloat()
        val maxPull = dp(118).toFloat()

        listView.setOnTouchListener { view, event ->
            if (additionalTouchListener?.invoke(view, event) == true) {
                return@setOnTouchListener true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = event.rawY
                    pulling = false
                    distance = 0f
                    eligible = onRefresh != null && !listView.canScrollVertically(-1)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!eligible) return@setOnTouchListener false
                    val raw = event.rawY - startY
                    if (raw > slop) pulling = true
                    if (!pulling) return@setOnTouchListener false
                    distance = ((raw - slop) * 0.62f).coerceIn(0f, maxPull)
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    view.isPressed = false
                    view.cancelLongPress()
                    view.translationY = distance * 0.12f
                    refreshIndicator.setPull(distance)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!pulling) return@setOnTouchListener false
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    view.animate().translationY(0f).setDuration(280L)
                        .setInterpolator(android.view.animation.DecelerateInterpolator(1.7f)).start()
                    if (event.actionMasked == MotionEvent.ACTION_UP && distance >= threshold) {
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                        refreshIndicator.launch()
                        val done = onRefresh
                        if (done != null) done { refreshIndicator.finish() }
                        else refreshIndicator.cancelPull()
                    } else {
                        refreshIndicator.cancelPull()
                    }
                    pulling = false
                    eligible = false
                    true
                }
                else -> pulling
            }
        }
    }

    /**
     * Puts [header] above the list.
     *
     * It is a real ListView header, so it scrolls away with the rows instead of
     * eating a fixed band of the screen — a recommendation shelf that never leaves is
     * a wall between you and your library, not a suggestion.
     */
    fun setHeader(header: android.view.View?) {
        // addHeaderView throws once an adapter is set, so the caller sets this before
        // the adapter; clearing is only used when there is none.
        if (header != null && listView.adapter == null) listView.addHeaderView(header, null, true)
    }

    fun showEmpty(message: String) {
        emptyView.text = message
        // Keep the empty ListView attached and touchable underneath the message:
        // library-backed empty states must still accept a pull-to-refresh gesture.
        listView.visibility = View.VISIBLE
        if (emptyView.visibility != View.VISIBLE) {
            Motion.fade(emptyView, true)
        }
    }

    fun hideEmpty() {
        if (emptyView.visibility == View.VISIBLE) Motion.fade(emptyView, false)
        listView.visibility = View.VISIBLE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

/** Small builder for the "shuffle all / filter" header used above lists. */
object Headers {

    fun quickActions(
        context: Context,
        labels: List<Pair<String, () -> Unit>>
    ): LinearLayout {
        val colors = Theme.colors(context)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(context, 12), dp(context, 4), dp(context, 12), dp(context, 8))
        }
        labels.forEach { (label, action) ->
            val button = TextView(context).apply {
                text = label
                setTextColor(colors.textPrimary)
                textSize = 12.5f
                gravity = Gravity.CENTER
                setPadding(dp(context, 14), dp(context, 9), dp(context, 14), dp(context, 9))
                background = Theme.rounded(colors.surfaceAlt, dp(context, 999).toFloat(), colors.divider)
                setOnClickListener { action() }
            }
            val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            params.marginEnd = dp(context, 8)
            row.addView(button, params)
        }
        return row
    }

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun sectionTitle(context: Context, text: String): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(Theme.colors(context).textSecondary)
            textSize = 11f
            letterSpacing = 0.1f
            setPadding(dp(context, 20), dp(context, 12), dp(context, 20), dp(context, 6))
        }

    fun maxHeight(default: Int): Int = max(default, 0)
}
